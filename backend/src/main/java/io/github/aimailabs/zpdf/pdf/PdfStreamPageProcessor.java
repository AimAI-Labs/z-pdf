package io.github.aimailabs.zpdf.pdf;

import static io.github.aimailabs.zpdf.pdf.PdfStreamCommandFormatter.formatCommand;
import static io.github.aimailabs.zpdf.pdf.PdfStreamCommandFormatter.formatInlineImageDict;
import static io.github.aimailabs.zpdf.pdf.PdfStreamPageCollector.nameValue;
import static io.github.aimailabs.zpdf.pdf.PdfStreamPageCollector.objectRect;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;

import com.itextpdf.kernel.geom.Matrix;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfLiteral;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfResources;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.canvas.parser.PdfCanvasProcessor;
import io.github.aimailabs.zpdf.pdf.PdfStreamCommandFormatter.FormattedRaw;
import io.github.aimailabs.zpdf.pdf.PdfStreamCommandFormatter.OmissionCollector;

final class PdfStreamPageProcessor extends PdfCanvasProcessor {
    private static final int MAX_TRACKED_RAW_COMMANDS = 48;

    private static final Set<String> TEXT_STATE_OPS = Set.of(
            "Tf", "Tm", "Td", "TD", "T*", "Tc", "Tw", "Tz", "TL", "Tr", "Ts");
    private static final Set<String> TEXT_DRAW_OPS = Set.of("Tj", "TJ", "'", "\"");
    private static final Set<String> PATH_BUILD_OPS = Set.of("m", "l", "c", "v", "y", "h", "re", "W", "W*");
    private static final Set<String> PATH_PAINT_OPS = Set.of(
            "S", "s", "f", "F", "f*", "B", "B*", "b", "b*", "n");

    private final PdfStreamPageCollector collector;
    private final Deque<StreamCapture> captures = new ArrayDeque<>();

    PdfStreamPageProcessor(PdfStreamPageCollector collector) {
        super(collector);
        this.collector = collector;
        var operators = new PdfName[] { PdfName.XObject, PdfName.Shading };
        for (PdfName category : operators) {
            String operator = PdfName.XObject.equals(category) ? "Do" : "sh";
            var original = registerContentOperator(operator, (processor, literal, operands) -> {});
            registerContentOperator(operator, (processor, literal, operands) -> {
                if (!operands.isEmpty() && operands.getFirst() instanceof PdfName name
                        && getResources().getResourceObject(category, name) instanceof PdfDictionary resource) {
                    Matrix ctm = getGraphicsState().getCtm();
                    if (PdfName.Shading.equals(category)) {
                        Integer shadingType = resource.getAsInt(PdfName.ShadingType);
                        collector.addObject("SHADING", shadingType == null ? null : shadingType.toString(),
                                name.getValue(), objectRect(resource.getAsArray(PdfName.BBox), ctm));
                    } else if (!PdfName.Image.equals(resource.getAsName(PdfName.Subtype))) {
                        var matrix = resource.getAsArray(PdfName.Matrix);
                        if (matrix != null && matrix.size() == 6) {
                            float[] m = matrix.toFloatArray();
                            ctm = new Matrix(m[0], m[1], m[2], m[3], m[4], m[5]).multiply(ctm);
                        }
                        collector.addObject("XOBJECT", nameValue(resource.getAsName(PdfName.Subtype)),
                                name.getValue(), objectRect(resource.getAsArray(PdfName.BBox), ctm));
                    }
                }
                if (original != null) {
                    original.invoke(processor, literal, operands);
                }
            });
        }
    }

    @Override
    public void processContent(byte[] contentBytes, PdfResources resources) {
        collector.clearPendingRawContent();
        captures.push(new StreamCapture());
        try {
            super.processContent(contentBytes, resources);
        } finally {
            captures.pop();
            collector.clearPendingRawContent();
        }
    }

    @Override
    protected void invokeOperator(PdfLiteral operator, List<PdfObject> operands) {
        StreamCapture capture = captures.peek();
        if (capture != null && operator != null) {
            String op = operator.toString();
            switch (op) {
                case "q" -> capture.pushState();
                case "Q" -> capture.popState();
                case "cm" -> capture.lastCtm = formatCommand(operator, operands);
                case "w" -> capture.lastLineWidth = formatCommand(operator, operands);
                case "BT" -> {
                    capture.textCommands.clear();
                    capture.droppedTextCommands = 0;
                    capture.textCommands.add(new FormattedRaw("BT", List.of()));
                }
                case "ET" -> {
                    capture.textCommands.clear();
                    capture.droppedTextCommands = 0;
                }
                case "Do", "sh" -> collector.setPendingRawContent(
                        capture.buildResourceSnippet(formatCommand(operator, operands)));
                case "EI" -> {
                    if (!operands.isEmpty() && operands.getFirst() instanceof PdfStream stream) {
                        FormattedRaw dict = formatInlineImageDict(stream);
                        OmissionCollector omissions = new OmissionCollector();
                        omissions.addAll(dict.omissions());
                        omissions.add("内联图像像素数据已摘要为长度占位（共 " + stream.getLength() + " B）");
                        collector.setPendingRawContent(capture.buildResourceSnippet(new FormattedRaw(
                                "BI\n" + dict.text() + "\nID <" + stream.getLength() + " bytes>\nEI",
                                omissions.snapshot())));
                    }
                }
                default -> {
                    if (TEXT_STATE_OPS.contains(op)) {
                        capture.droppedTextCommands += StreamCapture.appendBounded(
                                capture.textCommands, formatCommand(operator, operands));
                    } else if (TEXT_DRAW_OPS.contains(op)) {
                        collector.setPendingRawContent(
                                capture.buildTextSnippet(formatCommand(operator, operands)));
                    } else if (PATH_BUILD_OPS.contains(op)) {
                        capture.droppedPathCommands += StreamCapture.appendBounded(
                                capture.pathCommands, formatCommand(operator, operands));
                    } else if (PATH_PAINT_OPS.contains(op)) {
                        collector.setPendingRawContent(
                                capture.buildPathSnippet(formatCommand(operator, operands)));
                    }
                }
            }
        }
        try {
            super.invokeOperator(operator, operands);
        } finally {
            collector.clearPendingRawContent();
        }
    }

    private static final class StreamCapture {
        private final Deque<FormattedRaw> stateCtmStack = new ArrayDeque<>();
        private final List<FormattedRaw> textCommands = new ArrayList<>();
        private final List<FormattedRaw> pathCommands = new ArrayList<>();
        private int droppedTextCommands;
        private int droppedPathCommands;
        private FormattedRaw lastCtm;
        private FormattedRaw lastLineWidth;

        private void pushState() {
            stateCtmStack.push(lastCtm == null ? FormattedRaw.EMPTY : lastCtm);
        }

        private void popState() {
            if (!stateCtmStack.isEmpty()) {
                FormattedRaw saved = stateCtmStack.pop();
                lastCtm = saved.text() == null ? null : saved;
            }
        }

        private static int appendBounded(List<FormattedRaw> target, FormattedRaw command) {
            int dropped = 0;
            if (target.size() >= MAX_TRACKED_RAW_COMMANDS) {
                target.removeFirst();
                dropped = 1;
            }
            target.add(command);
            return dropped;
        }

        private FormattedRaw buildTextSnippet(FormattedRaw drawCommand) {
            StringBuilder out = new StringBuilder();
            OmissionCollector omissions = new OmissionCollector();
            for (FormattedRaw header : textCommands) {
                if (header.text() != null) {
                    out.append(header.text()).append('\n');
                }
                omissions.addAll(header.omissions());
            }
            if (droppedTextCommands > 0) {
                omissions.add("前置绘制指令超过 " + MAX_TRACKED_RAW_COMMANDS + " 条，较早的 "
                        + droppedTextCommands + " 条状态/路径指令已省略");
            }
            if (drawCommand.text() != null) {
                out.append(drawCommand.text());
            }
            omissions.addAll(drawCommand.omissions());
            textCommands.clear();
            droppedTextCommands = 0;
            return new FormattedRaw(out.toString(), omissions.snapshot());
        }

        private FormattedRaw buildPathSnippet(FormattedRaw paintCommand) {
            if (pathCommands.isEmpty()) {
                return paintCommand;
            }
            StringBuilder out = new StringBuilder();
            OmissionCollector omissions = new OmissionCollector();
            if (lastCtm != null && lastCtm.text() != null) {
                out.append(lastCtm.text()).append('\n');
                omissions.addAll(lastCtm.omissions());
            }
            if (lastLineWidth != null && lastLineWidth.text() != null) {
                out.append(lastLineWidth.text()).append('\n');
                omissions.addAll(lastLineWidth.omissions());
            }
            for (FormattedRaw segment : pathCommands) {
                if (segment.text() != null) {
                    out.append(segment.text()).append('\n');
                }
                omissions.addAll(segment.omissions());
            }
            if (droppedPathCommands > 0) {
                omissions.add("前置绘制指令超过 " + MAX_TRACKED_RAW_COMMANDS + " 条，较早的 "
                        + droppedPathCommands + " 条状态/路径指令已省略");
            }
            if (paintCommand.text() != null) {
                out.append(paintCommand.text());
            }
            omissions.addAll(paintCommand.omissions());
            pathCommands.clear();
            droppedPathCommands = 0;
            lastLineWidth = null;
            return new FormattedRaw(out.toString(), omissions.snapshot());
        }

        private FormattedRaw buildResourceSnippet(FormattedRaw command) {
            if (lastCtm == null || lastCtm.text() == null) {
                return command;
            }
            OmissionCollector omissions = new OmissionCollector();
            omissions.addAll(lastCtm.omissions());
            omissions.addAll(command.omissions());
            String snippet = lastCtm.text() + '\n' + (command.text() == null ? "" : command.text());
            lastCtm = null;
            return new FormattedRaw(snippet, omissions.snapshot());
        }
    }
}
