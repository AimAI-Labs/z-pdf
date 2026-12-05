package io.github.aimailabs.zpdf.composer;

import java.util.List;

import com.itextpdf.kernel.pdf.PdfDocument;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParsedControl;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParsedPage;

interface TemplateParsingStrategy {

    Result parse(PdfDocument document, List<ParsedPage> pages);

    record Result(List<ParsedPage> pages, List<ParsedControl> controls) {
    }
}
