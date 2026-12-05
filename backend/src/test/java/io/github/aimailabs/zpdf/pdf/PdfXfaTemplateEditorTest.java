package io.github.aimailabs.zpdf.pdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import com.itextpdf.kernel.geom.PageSize;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfString;
import com.itextpdf.kernel.pdf.PdfWriter;
import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.error.ApiProblem;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PdfXfaTemplateEditorTest {

    @TempDir
    Path tempDir;

    private PdfInspection newInspection() {
        var props = new WorkbenchProperties(
                new WorkbenchProperties.Temp(tempDir.toString(), 1024L),
                new WorkbenchProperties.Features(true, true),
                new WorkbenchProperties.Limits(26_214_400L, 150, 2, 4, Duration.ofSeconds(15)));
        return new PdfInspection(props, new SimpleMeterRegistry());
    }

    @Test
    void extractsAndEditsArrayPacketXfaTemplateBindingsWhilePreservingDeclarationAndOtherPackets()
            throws IOException {
        Path source = createArrayXfaPdf();
        var inspection = newInspection();
        var extractor = new PdfXfaExtractor(inspection);
        var editor = new PdfXfaTemplateEditor(inspection, extractor);

        var initial = extractor.extract(source);
        assertThat(initial.present()).isTrue();
        assertThat(initial.templateEditable()).isTrue();
        assertThat(initial.templateFields()).hasSize(4);

        var companyField = initial.templateFields().stream()
                .filter(f -> "CompanyName".equals(f.name()))
                .findFirst()
                .orElseThrow();
        assertThat(companyField.bindMatch()).isEqualTo("once");
        assertThat(companyField.uiKind()).isEqualTo("textEdit");
        assertThat(companyField.caption()).isEqualTo("公司名称");
        assertThat(companyField.defaultValue()).isEqualTo("Default Co");

        var amountField = initial.templateFields().stream()
                .filter(f -> "Amount".equals(f.name()))
                .findFirst()
                .orElseThrow();
        assertThat(amountField.bindMatch()).isEqualTo("dataRef");
        assertThat(amountField.bindRef()).isEqualTo("$.Invoice.Amount");

        var currencyField = initial.templateFields().stream()
                .filter(f -> "Currency".equals(f.name()))
                .findFirst()
                .orElseThrow();

        var radioGroup = initial.templateFields().stream()
                .filter(f -> "PayMode".equals(f.name()))
                .findFirst()
                .orElseThrow();
        assertThat(radioGroup.tag()).isEqualTo("exclGroup");

        Path edited = tempDir.resolve("edited-array.pdf");
        var changes = List.of(
                new PdfXfaTemplateEditor.BindingChange(
                        companyField.nodePath(),
                        "CompanyName",
                        "TaxpayerName",
                        "dataRef",
                        "$.Header.TaxpayerName",
                        "text{XXXXXXXX}",
                        true,
                        "Acme Ltd"),
                new PdfXfaTemplateEditor.BindingChange(
                        amountField.nodePath(),
                        "Amount",
                        "Amount",
                        "none",
                        null,
                        "",
                        true,
                        ""),
                new PdfXfaTemplateEditor.BindingChange(
                        currencyField.nodePath(),
                        "Currency",
                        "Currency",
                        "global",
                        null,
                        null,
                        false,
                        null),
                new PdfXfaTemplateEditor.BindingChange(
                        radioGroup.nodePath(),
                        "PayMode",
                        "PayMode",
                        "dataRef",
                        "$.Payment.Mode",
                        null,
                        false,
                        null));

        try (OutputStream out = Files.newOutputStream(edited)) {
            editor.apply(source, out, changes);
        }
        editor.confirm(edited, changes);

        var after = extractor.extract(edited);
        assertThat(after.templateEditable()).isTrue();
        assertThat(after.packets()).extracting(PdfXfaExtractor.XfaPacket::name)
                .containsExactly("preamble", "template", "datasets", "postamble");

        var updatedTemplatePacket = after.packets().stream()
                .filter(p -> "template".equals(p.name()))
                .findFirst()
                .orElseThrow();
        assertThat(updatedTemplatePacket.xml().stripLeading()).doesNotStartWith("<?xml");

        var updatedCompany = after.templateFields().stream()
                .filter(f -> companyField.nodePath().equals(f.nodePath()))
                .findFirst()
                .orElseThrow();
        assertThat(updatedCompany.name()).isEqualTo("TaxpayerName");
        assertThat(updatedCompany.bindMatch()).isEqualTo("dataRef");
        assertThat(updatedCompany.bindRef()).isEqualTo("$.Header.TaxpayerName");
        assertThat(updatedCompany.dataPattern()).isEqualTo("text{XXXXXXXX}");
        assertThat(updatedCompany.defaultValue()).isEqualTo("Acme Ltd");

        var updatedAmount = after.templateFields().stream()
                .filter(f -> amountField.nodePath().equals(f.nodePath()))
                .findFirst()
                .orElseThrow();
        assertThat(updatedAmount.bindMatch()).isEqualTo("none");
        assertThat(updatedAmount.bindRef()).isNull();
        assertThat(updatedAmount.dataPattern()).isNull();
        assertThat(updatedAmount.defaultValue()).isEmpty();

        var updatedCurrency = after.templateFields().stream()
                .filter(f -> currencyField.nodePath().equals(f.nodePath()))
                .findFirst()
                .orElseThrow();
        assertThat(updatedCurrency.bindMatch()).isEqualTo("global");

        var updatedRadio = after.templateFields().stream()
                .filter(f -> radioGroup.nodePath().equals(f.nodePath()))
                .findFirst()
                .orElseThrow();
        assertThat(updatedRadio.bindMatch()).isEqualTo("dataRef");
        assertThat(updatedRadio.bindRef()).isEqualTo("$.Payment.Mode");
    }

    @Test
    void editsSingleStreamXdpTemplateAndRejectsInvalidDataRef() throws IOException {
        Path source = createSingleStreamXfaPdf();
        var inspection = newInspection();
        var extractor = new PdfXfaExtractor(inspection);
        var editor = new PdfXfaTemplateEditor(inspection, extractor);

        var initial = extractor.extract(source);
        assertThat(initial.templateEditable()).isTrue();
        assertThat(initial.templateFields()).hasSize(1);
        var field = initial.templateFields().getFirst();

        Path invalidTarget = tempDir.resolve("invalid.pdf");
        assertThatThrownBy(() -> {
            try (OutputStream out = Files.newOutputStream(invalidTarget)) {
                editor.apply(source, out, List.of(new PdfXfaTemplateEditor.BindingChange(
                        field.nodePath(), "Title", "Title", "dataRef", "   ", null, false, null)));
            }
        }).isInstanceOf(ApiProblem.class)
                .hasMessageContaining("dataRef");

        Path edited = tempDir.resolve("edited-stream.pdf");
        var changes = List.of(new PdfXfaTemplateEditor.BindingChange(
                field.nodePath(), "Title", "DocumentTitle", "dataRef", "$.Doc.Title", null, true, "Updated"));
        try (OutputStream out = Files.newOutputStream(edited)) {
            editor.apply(source, out, changes);
        }
        editor.confirm(edited, changes);

        var after = extractor.extract(edited);
        assertThat(after.packets()).hasSize(1);
        assertThat(after.packets().getFirst().xml().stripLeading()).startsWith("<?xml");
        assertThat(after.templateFields().getFirst().name()).isEqualTo("DocumentTitle");
        assertThat(after.templateFields().getFirst().bindRef()).isEqualTo("$.Doc.Title");
        assertThat(after.templateFields().getFirst().defaultValue()).isEqualTo("Updated");
    }

    private Path createArrayXfaPdf() throws IOException {
        Path target = tempDir.resolve("array-xfa.pdf");
        String preamble = "<xdp:xdp xmlns:xdp=\"http://ns.adobe.com/xdp/\">";
        String template = """
                <template xmlns="http://www.xfa.org/schema/xfa-template/3.3/">
                  <subform name="Form1" layout="tb">
                    <pageSet>
                      <pageArea name="Page1">
                        <medium stock="a4" short="595pt" long="842pt"/>
                      </pageArea>
                    </pageSet>
                    <subform name="Header">
                      <field name="CompanyName" w="180pt" h="24pt">
                        <ui><textEdit/></ui>
                        <caption><value><text>公司名称</text></value></caption>
                        <value><text>Default Co</text></value>
                      </field>
                      <field name="Amount" w="120pt" h="24pt">
                        <ui><numericEdit/></ui>
                        <bind match="dataRef" ref="$.Invoice.Amount">
                          <picture>num{z,zz9.99}</picture>
                        </bind>
                        <value><decimal>100.00</decimal></value>
                      </field>
                      <field name="Currency" w="80pt" h="24pt">
                        <ui><choiceList/></ui>
                      </field>
                      <exclGroup name="PayMode" w="180pt" h="28pt">
                        <field name="Cash"><ui><checkButton/></ui></field>
                        <field name="Card"><ui><checkButton/></ui></field>
                      </exclGroup>
                    </subform>
                  </subform>
                </template>""";
        String datasets = """
                <xfa:datasets xmlns:xfa="http://www.xfa.org/schema/xfa-data/1.0/">
                  <xfa:data>
                    <Form1>
                      <Header><TaxpayerName>Acme Ltd</TaxpayerName></Header>
                      <Invoice><Amount>100.00</Amount></Invoice>
                    </Form1>
                  </xfa:data>
                </xfa:datasets>""";
        String postamble = "</xdp:xdp>";

        try (var document = new PdfDocument(new PdfWriter(target.toFile()))) {
            document.addNewPage(PageSize.A4);
            var acroForm = new PdfDictionary();
            var xfa = new PdfArray();
            xfa.add(new PdfString("preamble"));
            xfa.add(new PdfStream(preamble.getBytes(StandardCharsets.UTF_8)));
            xfa.add(new PdfString("template"));
            xfa.add(new PdfStream(template.getBytes(StandardCharsets.UTF_8)));
            xfa.add(new PdfString("datasets"));
            xfa.add(new PdfStream(datasets.getBytes(StandardCharsets.UTF_8)));
            xfa.add(new PdfString("postamble"));
            xfa.add(new PdfStream(postamble.getBytes(StandardCharsets.UTF_8)));
            acroForm.put(PdfName.XFA, xfa);
            document.getCatalog().put(PdfName.AcroForm, acroForm);
        }
        return target;
    }

    private Path createSingleStreamXfaPdf() throws IOException {
        Path target = tempDir.resolve("single-xfa.pdf");
        String xdp = """
                <?xml version="1.0" encoding="UTF-8"?>
                <xdp:xdp xmlns:xdp="http://ns.adobe.com/xdp/">
                  <template xmlns="http://www.xfa.org/schema/xfa-template/3.3/">
                    <subform name="Root">
                      <field name="Title" w="200pt" h="24pt">
                        <ui><textEdit/></ui>
                        <bind match="once"/>
                      </field>
                    </subform>
                  </template>
                </xdp:xdp>""";
        try (var document = new PdfDocument(new PdfWriter(target.toFile()))) {
            document.addNewPage(PageSize.A4);
            var acroForm = new PdfDictionary();
            acroForm.put(PdfName.XFA, new PdfStream(xdp.getBytes(StandardCharsets.UTF_8)));
            document.getCatalog().put(PdfName.AcroForm, acroForm);
        }
        return target;
    }
}
