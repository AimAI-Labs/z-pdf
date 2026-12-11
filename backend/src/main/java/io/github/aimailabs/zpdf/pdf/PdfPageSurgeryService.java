package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.MemoryLimitsAwareHandler;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.ReaderProperties;
import com.itextpdf.kernel.utils.PdfMerger;
import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.error.ApiProblem;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 轻量无状态页面手术服务：支持页面提取、删除、重排、旋转、裁剪与多文件合并，所有 I/O 均在请求级临时区完成。
 */
@Component
public class PdfPageSurgeryService {
    private static final float MIN_CROP_SIZE_PT = 36f;
    private static final int MAX_MERGE_FILES = 10;

    private final PdfInspection inspection;
    private final int maxPages;

    public PdfPageSurgeryService(PdfInspection inspection, WorkbenchProperties properties) {
        this.inspection = inspection;
        this.maxPages = properties.limits().maxPages();
    }

    public void operate(
            Path sourcePath,
            PdfInspection.Metadata metadata,
            OutputStream output,
            PageOperateRequest request) throws IOException {
        if (request == null) {
            throw ApiProblem.badRequest("Page surgery request is required.");
        }
        if (metadata.hasSignature()) {
            throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY",
                    "Signed PDFs cannot undergo page surgery. Sanitize/strip signatures first.");
        }
        if (metadata.format() == PdfInspection.Format.XFA
                || metadata.format() == PdfInspection.Format.HYBRID_XFA) {
            throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY",
                    "Dynamic or hybrid XFA forms do not support page extraction or rotation.");
        }

        int sourcePages = metadata.pageCount();
        List<Integer> targetOrder = normalizePages(request.pages(), sourcePages);
        if (targetOrder.size() > maxPages) {
            throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "PAGE_LIMIT",
                    "Output PDF exceeds maximum page limit.");
        }

        inspection.read(sourcePath, srcDoc -> {
            try (PdfDocument destDoc = new PdfDocument(new PdfWriter(output))) {
                srcDoc.copyPagesTo(targetOrder, destDoc);
                int destCount = destDoc.getNumberOfPages();

                if (request.rotations() != null) {
                    for (var entry : request.rotations().entrySet()) {
                        Integer pageNo = entry.getKey();
                        Integer deltaDeg = entry.getValue();
                        if (pageNo == null || deltaDeg == null || pageNo < 1 || pageNo > destCount) {
                            continue;
                        }
                        int normalized = ((deltaDeg % 360) + 360) % 360;
                        if (normalized % 90 != 0) {
                            throw ApiProblem.badRequest("Rotation angle must be a multiple of 90 degrees.");
                        }
                        if (normalized != 0) {
                            PdfPage page = destDoc.getPage(pageNo);
                            page.setRotation((page.getRotation() + normalized) % 360);
                        }
                    }
                }

                if (request.crop() != null && request.crop().hasMargin()) {
                    CropMargin crop = request.crop();
                    List<Integer> cropTargets = (crop.targetPages() == null || crop.targetPages().isEmpty())
                            ? allPageNumbers(destCount)
                            : crop.targetPages();
                    for (Integer pageNo : cropTargets) {
                        if (pageNo == null || pageNo < 1 || pageNo > destCount) {
                            continue;
                        }
                        PdfPage page = destDoc.getPage(pageNo);
                        Rectangle box = page.getCropBox();
                        float left = sanitizeMargin(crop.left());
                        float right = sanitizeMargin(crop.right());
                        float top = sanitizeMargin(crop.top());
                        float bottom = sanitizeMargin(crop.bottom());
                        float newWidth = box.getWidth() - left - right;
                        float newHeight = box.getHeight() - top - bottom;
                        if (newWidth < MIN_CROP_SIZE_PT || newHeight < MIN_CROP_SIZE_PT) {
                            throw ApiProblem.badRequest("Crop margins leave page area smaller than 36pt.");
                        }
                        page.setCropBox(new Rectangle(box.getLeft() + left, box.getBottom() + bottom,
                                newWidth, newHeight));
                    }
                }
            }
            return null;
        });
    }

    public void merge(List<Path> sources, OutputStream output) throws IOException {
        if (sources == null || sources.size() < 2 || sources.size() > MAX_MERGE_FILES) {
            throw ApiProblem.badRequest("Provide between 2 and 10 PDF files to merge.");
        }

        int totalPages = 0;
        for (Path source : sources) {
            PdfInspection.Metadata meta = inspection.inspect(source);
            if (meta.format() == PdfInspection.Format.XFA
                    || meta.format() == PdfInspection.Format.HYBRID_XFA) {
                throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY",
                        "XFA forms cannot be merged directly.");
            }
            totalPages += meta.pageCount();
            if (totalPages > maxPages) {
                throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "PAGE_LIMIT",
                        "Merged PDF exceeds maximum limit of " + maxPages + " pages.");
            }
        }

        try (PdfDocument destDoc = new PdfDocument(new PdfWriter(output))) {
            PdfMerger merger = new PdfMerger(destDoc);
            for (Path source : sources) {
                var memory = new MemoryLimitsAwareHandler()
                        .setMaxSizeOfSingleDecompressedPdfStream(16 * 1024 * 1024)
                        .setMaxSizeOfDecompressedPdfStreamsSum(64L * 1024 * 1024);
                memory.setMaxNumberOfElementsInXrefStructure(250_000);
                try (PdfReader reader = PdfInspection.openReader(
                        source, new ReaderProperties().setMemoryLimitsAwareHandler(memory));
                        PdfDocument srcDoc = new PdfDocument(reader)) {
                    merger.merge(srcDoc, 1, srcDoc.getNumberOfPages());
                }
            }
        }
    }

    private static List<Integer> normalizePages(List<Integer> pages, int sourcePages) {
        if (pages == null || pages.isEmpty()) {
            return allPageNumbers(sourcePages);
        }
        for (Integer p : pages) {
            if (p == null || p < 1 || p > sourcePages) {
                throw ApiProblem.badRequest("Page number out of bounds: " + p);
            }
        }
        return pages;
    }

    private static List<Integer> allPageNumbers(int count) {
        List<Integer> list = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            list.add(i);
        }
        return list;
    }

    private static float sanitizeMargin(double value) {
        if (!Double.isFinite(value) || value < 0) {
            throw ApiProblem.badRequest("Crop margins must be non-negative finite numbers.");
        }
        return (float) value;
    }

    public record CropMargin(
            double top,
            double right,
            double bottom,
            double left,
            List<Integer> targetPages) {
        public boolean hasMargin() {
            return top > 0 || right > 0 || bottom > 0 || left > 0;
        }
    }

    public record PageOperateRequest(
            List<Integer> pages,
            Map<Integer, Integer> rotations,
            CropMargin crop) {
    }
}
