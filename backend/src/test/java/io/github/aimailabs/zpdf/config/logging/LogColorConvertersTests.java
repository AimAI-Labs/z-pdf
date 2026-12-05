package io.github.aimailabs.zpdf.config.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.ansi.AnsiOutput;

class LogColorConvertersTests {

	private static final Pattern SGR = Pattern.compile("\u001B\\[([0-9;]*)m");

	private final LoggerContext context = new LoggerContext();
	private final Logger logger = this.context.getLogger("io.github.aimailabs.zpdf.workbench.PdfWorkbenchService");

	@AfterEach
	void resetAnsi() {
		AnsiOutput.setEnabled(AnsiOutput.Enabled.DETECT);
		AnsiOutput.setConsoleAvailable(null);
	}

	@Test
	void levelColumnUsesDistinctColorsPerLevel() {
		AnsiOutput.setEnabled(AnsiOutput.Enabled.ALWAYS);

		assertThat(sgrCodes(convertLevel(Level.INFO))).anySatisfy(code -> assertThat(code).contains("32"));
		assertThat(sgrCodes(convertLevel(Level.DEBUG))).anySatisfy(code -> assertThat(code).contains("36"));
		assertThat(sgrCodes(convertLevel(Level.ERROR))).anySatisfy(code -> assertThat(code).contains("91"));
		assertThat(sgrCodes(convertLevel(Level.TRACE))).anySatisfy(code -> assertThat(code).contains("90"));
		assertThat(stripAnsi(convertLevel(Level.INFO))).isEqualTo("INFO ");
	}

	@Test
	void levelColumnFallsBackToPlainTextWhenAnsiIsDisabled() {
		AnsiOutput.setEnabled(AnsiOutput.Enabled.NEVER);

		assertThat(convertLevel(Level.WARN)).isEqualTo("WARN ");
		assertThat(convertLevel(Level.ERROR)).isEqualTo("ERROR");
	}

	@Test
	void successfulAndAccentTokensAreHighlighted() {
		AnsiOutput.setEnabled(AnsiOutput.Enabled.ALWAYS);
		String message = "pdf_op action=INSPECT result=SUCCEEDED bytes=12";
		String highlighted = convertMessage(message);

		assertThat(stripAnsi(highlighted)).isEqualTo(message);
		assertThat(sgrCodes(highlighted)).anySatisfy(code -> assertThat(code).contains("32"));
		assertThat(sgrCodes(highlighted)).anySatisfy(code -> assertThat(code).contains("36"));
	}

	@Test
	void rejectedAndFailedTokensUseWarningAndFailureColors() {
		AnsiOutput.setEnabled(AnsiOutput.Enabled.ALWAYS);

		assertThat(sgrCodes(convertMessage("pdf_sign result=REJECTED reason=SIGNING_DISABLED")))
				.anySatisfy(code -> assertThat(code).contains("33"));
		assertThat(sgrCodes(convertMessage("pdf_parse result=FAILED reason=ENCRYPTED")))
				.anySatisfy(code -> assertThat(code).contains("91"));
	}

	@Test
	void unknownValuesKeepTheirPlainText() {
		AnsiOutput.setEnabled(AnsiOutput.Enabled.ALWAYS);
		String message = "pdf_field result=BRAND_NEW_CODE";

		assertThat(convertMessage(message)).isEqualTo(message);
	}

	@Test
	void statusMessageIsUnchangedWhenAnsiIsDisabled() {
		AnsiOutput.setEnabled(AnsiOutput.Enabled.NEVER);
		String message = "pdf_parse result=FAILED reason=ENCRYPTED";

		assertThat(convertMessage(message)).isEqualTo(message);
	}

	@Test
	void traceColumnAppearsOnlyWhenMdcCarriesTraceId() {
		AnsiOutput.setEnabled(AnsiOutput.Enabled.ALWAYS);
		TraceIdConverter converter = new TraceIdConverter();
		converter.setContext(this.context);
		converter.start();

		LoggingEvent withoutTrace = event(Level.INFO, "message");
		withoutTrace.setMDCPropertyMap(Map.of());
		assertThat(converter.convert(withoutTrace)).isEmpty();

		LoggingEvent withTrace = event(Level.INFO, "message");
		withTrace.setMDCPropertyMap(Map.of("traceId", "0f4d6c1e-47c0-4f6f-9a3c-9b6a1f2d8e11"));
		assertThat(stripAnsi(converter.convert(withTrace))).isEqualTo("[0f4d6c1e-47c0-4f6f-9a3c-9b6a1f2d8e11] ");
	}

	private String convertLevel(Level level) {
		LevelColorConverter converter = new LevelColorConverter();
		converter.setContext(this.context);
		converter.start();
		return converter.convert(event(level, "message"));
	}

	private String convertMessage(String message) {
		StatusMessageConverter converter = new StatusMessageConverter();
		converter.setContext(this.context);
		converter.start();
		return converter.convert(event(Level.INFO, message));
	}

	private LoggingEvent event(Level level, String message) {
		return new LoggingEvent("io.github.aimailabs.zpdf.config.logging.LogColorConvertersTests", this.logger, level,
				message, null, null);
	}

	private List<String> sgrCodes(String value) {
		Matcher matcher = SGR.matcher(value);
		List<String> codes = new ArrayList<>();
		while (matcher.find()) {
			codes.add(matcher.group(1));
		}
		return codes;
	}

	private String stripAnsi(String value) {
		return SGR.matcher(value).replaceAll("");
	}
}
