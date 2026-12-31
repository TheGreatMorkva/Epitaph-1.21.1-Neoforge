package net.paulem.epitaph.neoforge.logger;

import net.paulem.epitaph.common.wrapper.LoggerWrapper;
import org.slf4j.Logger;

public record NeoForgeLoggerWrapper(Logger logger) implements LoggerWrapper {
    @Override public void info(String msg) { logger.info(msg); }
    @Override public void warn(String msg) { logger.warn(msg); }
    @Override public void error(String msg) { logger.error(msg); }
}
