package io.github.aimailabs.zpdf.config.logging;

import ch.qos.logback.classic.pattern.ClassicConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import org.springframework.boot.ansi.AnsiColor;
import org.springframework.boot.ansi.AnsiOutput;
import org.springframework.boot.ansi.AnsiStyle;

/**
 * 级别列转换器：左对齐补白到 5 个字符，并按级别着色。
 *
 * <p>Spring Boot 4 的 {@code %clr} 默认映射只有 ERROR 红、WARN 黄，其余级别一律绿色；
 * DEBUG / TRACE 与 INFO 同色后无法一眼区分。这里显式指定每个级别的颜色，
 * ANSI 未启用时由 {@link AnsiOutput} 自动退化为纯文本。
 */
public class LevelColorConverter extends ClassicConverter {

	private static final int WIDTH = 5;

	@Override
	public String convert(ILoggingEvent event) {
		String level = event.getLevel().toString();
		String padded = String.format("%-" + WIDTH + "s", level);
		return switch (level) {
			case "ERROR" -> AnsiOutput.toString(AnsiColor.BRIGHT_RED, AnsiStyle.BOLD, padded, AnsiColor.DEFAULT);
			case "WARN" -> AnsiOutput.toString(AnsiColor.YELLOW, padded, AnsiColor.DEFAULT);
			case "INFO" -> AnsiOutput.toString(AnsiColor.GREEN, padded, AnsiColor.DEFAULT);
			case "DEBUG" -> AnsiOutput.toString(AnsiColor.CYAN, padded, AnsiColor.DEFAULT);
			case "TRACE" -> AnsiOutput.toString(AnsiColor.BRIGHT_BLACK, padded, AnsiColor.DEFAULT);
			default -> AnsiOutput.toString(AnsiColor.MAGENTA, padded, AnsiColor.DEFAULT);
		};
	}
}
