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
                    StreamCapture.appendBounded(capture.textCommands, "BT");
                }
                case "ET" -> capture.textCommands.clear();
                case "Do", "sh" -> collector.setPendingRawContent(
                        capture.buildResourceSnippet(formatCommand(operator, operands)));
                case "EI" -> {
                    if (!operands.isEmpty() && operands.getFirst() instanceof PdfStream stream) {
                        String dict = formatInlineImageDict(stream);
                        collector.setPendingRawContent(capture.buildResourceSnippet(
                                "BI\n" + dict + "\nID <" + stream.getLength() + " bytes>\nEI"));
                    }
                }
                default -> {
                    if (TEXT_STATE_OPS.contains(op)) {
                        StreamCapture.appendBounded(capture.textCommands, formatCommand(operator, operands));
                    } else if (TEXT_DRAW_OPS.contains(op)) {
                        collector.setPendingRawContent(
                                capture.buildTextSnippet(formatCommand(operator, operands)));
                    } else if (PATH_BUILD_OPS.contains(op)) {
                        StreamCapture.appendBounded(capture.pathCommands, formatCommand(operator, operands));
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
        private final Deque<String> stateCtmStack = new ArrayDeque<>();
        private final List<String> textCommands = new ArrayList<>();
        private final List<String> pathCommands = new ArrayList<>();
        private String lastCtm;
        private String lastLineWidth;

        private void pushState() {
            stateCtmStack.push(lastCtm == null ? "" : lastCtm);
        }

        private void popState() {
            if (!stateCtmStack.isEmpty()) {
                String saved = stateCtmStack.pop();
                lastCtm = saved.isEmpty() ? null : saved;
            }
        }

        private static void appendBounded(List<String> target, String command) {
            if (target.size() >= MAX_TRACKED_RAW_COMMANDS) {
                target.removeFirst();
            }
            target.add(command);
        }

        private String buildTextSnippet(String drawCommand) {
            StringBuilder out = new StringBuilder();
            for (String header : textCommands) {
                out.append(header).append('\n');
            }
            out.append(drawCommand);
            textCommands.clear();
            return out.toString();
        }

        private String buildPathSnippet(String paintCommand) {
            if (pathCommands.isEmpty()) {
                return paintCommand;
            }
            StringBuilder out = new StringBuilder();
            if (lastCtm != null) {
                out.append(lastCtm).append('\n');
            }
            if (lastLineWidth != null) {
                out.append(lastLineWidth).append('\n');
            }
            for (String segment : pathCommands) {
                out.append(segment).append('\n');
            }
            out.append(paintCommand);
            pathCommands.clear();
            lastLineWidth = null;
            return out.toString();
        }

        private String buildResourceSnippet(String command) {
            if (lastCtm == null) {
                return command;
            }
            String snippet = lastCtm + '\n' + command;
            lastCtm = null;
            return snippet;
        }
    }
}
