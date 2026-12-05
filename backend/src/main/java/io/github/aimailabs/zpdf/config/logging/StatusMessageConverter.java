package io.github.aimailabs.zpdf.config.logging;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ch.qos.logback.classic.pattern.ClassicConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import org.springframework.boot.ansi.AnsiColor;
import org.springframework.boot.ansi.AnsiOutput;
import org.springframework.boot.ansi.AnsiStyle;

/**
 * 消息列转换器：对结构化日志中的 {@code result=} / {@code status=} / {@code reason=} /
 * {@code action=} / {@code step=} 取值做语义着色。
 *
 * <p>本工程日志统一为 {@code 事件 action=... result=...} 形式，成功与失败只差一个单词。
 * 按取值着色后，成功、失败、拒绝三类结果在满屏日志中可以瞬时分辨，而键名和其它内容保持原色。
 *
 * <p>着色统一走 {@link AnsiOutput#toString}，未启用 ANSI 时输出与原消息完全一致，
 * 不会把转义序列写进重定向的日志文件。
 */
public class StatusMessageConverter extends ClassicConverter {

	private static final Pattern TOKEN = Pattern.compile(
			"(?<![A-Za-z0-9_])(action|step|result|status|reason)=([A-Z][A-Z0-9_]*)");

	private static final Set<String> SUCCESS_VALUES = Set.of(
			"SUCCEEDED", "PASSED", "VERIFIED", "READY", "ALLOCATED", "UP", "OK");

	private static final Set<String> FAILURE_VALUES = Set.of(
			"FAILED", "ERROR", "UNAVAILABLE", "TIMEOUT", "INVALID", "ENCRYPTED", "NOT_EXECUTED");

	private static final Set<String> WARNING_VALUES = Set.of(
			"REJECTED", "SKIPPED", "UNKNOWN", "TRUNCATED", "IGNORED");

	private static final Set<String> ACCENT_KEYS = Set.of("action", "step");

	@Override
	public String convert(ILoggingEvent event) {
		String message = event.getFormattedMessage();
		if (message == null || message.isEmpty()) {
			return message;
		}
		Matcher matcher = TOKEN.matcher(message);
		StringBuilder highlighted = new StringBuilder(message.length() + 32);
		while (matcher.find()) {
			String replacement = highlight(matcher.group(1), matcher.group(2), matcher.group());
			matcher.appendReplacement(highlighted, Matcher.quoteReplacement(replacement));
		}
		matcher.appendTail(highlighted);
		return highlighted.toString();
	}

	private String highlight(String key, String value, String token) {
		if (SUCCESS_VALUES.contains(value)) {
			return AnsiOutput.toString(AnsiColor.GREEN, token, AnsiColor.DEFAULT);
		}
		if (FAILURE_VALUES.contains(value)) {
			return AnsiOutput.toString(AnsiColor.BRIGHT_RED, AnsiStyle.BOLD, token, AnsiColor.DEFAULT);
		}
		if (WARNING_VALUES.contains(value)) {
			return AnsiOutput.toString(AnsiColor.YELLOW, token, AnsiColor.DEFAULT);
		}
		if (ACCENT_KEYS.contains(key)) {
			return AnsiOutput.toString(AnsiColor.CYAN, token, AnsiColor.DEFAULT);
		}
		return token;
	}
}
