package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

import com.itextpdf.io.source.GetBufferedRandomAccessSource;
import com.itextpdf.io.source.RandomAccessSourceFactory;
import com.itextpdf.kernel.exceptions.BadPasswordException;
import com.itextpdf.kernel.pdf.MemoryLimitsAwareHandler;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.ReaderProperties;
import com.itextpdf.kernel.pdf.StampingProperties;
import io.github.aimailabs.zpdf.api.ApiProblem;
import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class PdfInspection {
    private static final int MAX_FORM_NODES = 5_000;
    private static final PdfName USAGE_RIGHTS = new PdfName("UR");
    private final int maxPages;
    private final Semaphore slots;
    private final long parseTimeNanos;
    private final Timer processingTime;

    public PdfInspection(WorkbenchProperties properties, MeterRegistry meters) {
        maxPages = properties.limits().maxPages();
        int concurrency = properties.limits().maxConcurrentParse();
        if (maxPages < 1 || concurrency < 1) {
            throw new IllegalStateException("PDF page and concurrency limits must be positive");
        }
        slots = new Semaphore(concurrency);
        parseTimeNanos = properties.limits().parseTimeout().toNanos();
        if (parseTimeNanos < 1) {
            throw new IllegalStateException("The PDF processing time limit must be positive");
        }
        meters.gauge("zpdf.pdf.processing.active", slots, semaphore -> concurrency - semaphore.availablePermits());
        processingTime = meters.timer("zpdf.pdf.processing");
    }

    public enum Format {
        ACROFORM, XFA, HYBRID_XFA, PLAIN
    }

    public record Metadata(int pageCount, Format format, boolean hasSignature) {
    }

    public Metadata inspect(Path path) {
        return read(path, document -> {
            var catalog = document.getCatalog().getPdfObject();
            var form = catalog.getAsDictionary(PdfName.AcroForm);
            var fields = form == null ? null : form.getAsArray(PdfName.Fields);
            var permissions = catalog.getAsDictionary(PdfName.Perms);
            boolean signed = permissions != null && (permissions.containsKey(PdfName.DocMDP)
                    || permissions.containsKey(PdfName.UR3) || permissions.containsKey(USAGE_RIGHTS));
            boolean widgets = false;

            if (fields != null) {
                Set<PdfDictionary> seen = new HashSet<>();
                var stack = new ArrayDeque<FormNode>();
                enqueue(fields, null, null, 0, stack, 0);
                while (!stack.isEmpty()) {
                    FormNode node = stack.pop();
                    var field = node.dictionary();
                    if (!seen.add(field)) {
                        throw invalid();
                    }
                    PdfName type = field.getAsName(PdfName.FT);
                    if (type == null) {
                        type = node.inheritedType();
                    }
                    var value = field.get(PdfName.V);
                    signed |= (PdfName.Sig.equals(type) && value != null && !value.isNull())
                            || (value instanceof PdfDictionary signature && signature.containsKey(PdfName.ByteRange));
                    widgets |= PdfName.Widget.equals(field.getAsName(PdfName.Subtype));
                    PdfArray children = field.getAsArray(PdfName.Kids);
                    if (children != null) {
                        enqueue(children, field, type, node.depth() + 1, stack, seen.size());
                    }
                }
            }

            Format format;
            if (form != null && form.containsKey(PdfName.XFA)) {
                format = widgets ? Format.HYBRID_XFA : Format.XFA;
            } else {
                format = fields == null || fields.isEmpty() ? Format.PLAIN : Format.ACROFORM;
            }
            return new Metadata(document.getNumberOfPages(), format, signed);
        });
    }

    private record FormNode(PdfDictionary dictionary, PdfName inheritedType, int depth) {
    }

    private static void enqueue(PdfArray nodes, PdfDictionary parent, PdfName type, int depth,
            ArrayDeque<FormNode> stack, int visited) {
        if (depth > 64 || nodes.size() > MAX_FORM_NODES - visited - stack.size()) {
            throw invalid();
        }
        for (int index = 0; index < nodes.size(); index++) {
            PdfDictionary dictionary = nodes.getAsDictionary(index);
            if (dictionary == null || (dictionary.containsKey(PdfName.Parent)
                    && dictionary.getAsDictionary(PdfName.Parent) != parent)) {
                throw invalid();
            }
            stack.add(new FormNode(dictionary, type, depth));
        }
    }

    public <T> T read(Path path, Function<PdfDocument, T> action) {
        return read(path, (document, checkDeadline) -> action.apply(document));
    }

    <T> T read(Path path, BiFunction<PdfDocument, Runnable, T> action) {
        acquire();
        long started = System.nanoTime();
        long deadline = started + parseTimeNanos;
        try (PdfReader reader = reader(path)) {
            try (PdfDocument document = new PdfDocument(reader)) {
                checkDocument(reader, document, deadline);
                T result = action.apply(document, () -> checkTime(deadline));
                checkTime(deadline);
                if (reader.hasFixedXref()) {
                    throw invalid();
                }
                return result;
            } catch (RuntimeException e) {
                if (reader.isEncrypted()) {
                    throw encrypted();
                }
                throw e;
            }
        } catch (BadPasswordException e) {
            throw encrypted();
        } catch (ApiProblem e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw invalid();
        } finally {
            slots.release();
            processingTime.record(System.nanoTime() - started, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    public void edit(Path path, OutputStream output, Consumer<PdfDocument> action) throws IOException {
        acquire();
        long started = System.nanoTime();
        long deadline = started + parseTimeNanos;
        try (PdfReader reader = reader(path)) {
            var writer = new PdfWriter(output);
            try (PdfDocument document = new PdfDocument(reader, writer, new StampingProperties().useAppendMode())) {
                checkDocument(reader, document, deadline);
                action.accept(document);
                if (reader.hasFixedXref()) {
                    throw invalid();
                }
            } catch (RuntimeException e) {
                if (reader.isEncrypted()) {
                    throw encrypted();
                }
                throw e;
            }
            checkTime(deadline);
        } catch (BadPasswordException e) {
            throw encrypted();
        } catch (ApiProblem e) {
            throw e;
        } catch (RuntimeException e) {
            for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
                if (cause instanceof IOException io) {
                    throw io;
                }
            }
            throw invalid();
        } finally {
            slots.release();
            processingTime.record(System.nanoTime() - started, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    private void acquire() {
        if (!slots.tryAcquire()) {
            throw new ApiProblem(HttpStatus.TOO_MANY_REQUESTS, "PROCESSING_BUSY",
                    "PDF processing is busy. Try again shortly.");
        }
    }

    private PdfReader reader(Path path) throws IOException {
        var memory = new MemoryLimitsAwareHandler()
                .setMaxSizeOfSingleDecompressedPdfStream(16 * 1024 * 1024)
                .setMaxSizeOfDecompressedPdfStreamsSum(64L * 1024 * 1024);
        memory.setMaxNumberOfElementsInXrefStructure(250_000);
        return openReader(path, new ReaderProperties().setMemoryLimitsAwareHandler(memory))
                .setMemorySavingMode(true);
    }

    public static PdfReader openReader(Path path, ReaderProperties properties) throws IOException {
        var source = new GetBufferedRandomAccessSource(
                new RandomAccessSourceFactory()
                        .setForceRead(false)
                        .setUsePlainRandomAccess(true)
                        .createBestSource(path.toString()));
        try {
            return new PdfReader(source, properties);
        } catch (IOException | RuntimeException e) {
            try {
                source.close();
            } catch (IOException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    private void checkDocument(PdfReader reader, PdfDocument document, long deadline) {
        checkTime(deadline);
        if (reader.isEncrypted()) {
            throw encrypted();
        }
        int pages = document.getNumberOfPages();
        if (pages < 1 || reader.hasRebuiltXref()) {
            throw invalid();
        }
        if (pages > maxPages) {
            throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "PAGE_LIMIT", "The PDF has too many pages.");
        }
        for (int page = 1; page <= pages; page++) {
            checkTime(deadline);
            var crop = document.getPage(page).getCropBox();
            if (crop == null || !Float.isFinite(crop.getWidth()) || !Float.isFinite(crop.getHeight())
                    || !Float.isFinite(crop.getX()) || !Float.isFinite(crop.getY())
                    || crop.getWidth() <= 0 || crop.getHeight() <= 0) {
                throw invalid();
            }
        }
    }

    private static void checkTime(long deadline) {
        if (System.nanoTime() - deadline > 0) {
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "PROCESSING_TIMEOUT",
                    "PDF processing exceeded its time limit.");
        }
    }

    private static ApiProblem encrypted() {
        return new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "PDF_ENCRYPTED", "Encrypted PDFs are not supported.");
    }

    public static ApiProblem invalid() {
        return new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "PDF_INVALID", "The PDF is damaged or unsupported.");
    }
}
