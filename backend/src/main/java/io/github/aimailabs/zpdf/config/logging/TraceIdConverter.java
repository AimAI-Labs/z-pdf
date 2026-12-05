package io.github.aimailabs.zpdf.config.logging;

import ch.qos.logback.classic.pattern.ClassicConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import org.springframework.boot.ansi.AnsiColor;
import org.springframework.boot.ansi.AnsiOutput;

/**
 * traceId 列转换器：仅在 MDC 中存在 traceId 时输出 {@code [uuid] }，否则输出为空。
 *
 * <p>启动阶段的日志没有请求上下文，用空串占位可以避免固定打印 {@code [--]} 这类噪声；
 * 请求期间的日志则带上方括号的 traceId，便于和响应头 {@code X-Trace-Id} 对齐。
 */
public class TraceIdConverter extends ClassicConverter {

	private static final String MDC_KEY = "traceId";

	@Override
	public String convert(ILoggingEvent event) {
		String traceId = event.getMDCPropertyMap().get(MDC_KEY);
		if (traceId == null || traceId.isEmpty()) {
			return "";
		}
		return AnsiOutput.toString(AnsiColor.MAGENTA, "[" + traceId + "] ", AnsiColor.DEFAULT);
	}
}
