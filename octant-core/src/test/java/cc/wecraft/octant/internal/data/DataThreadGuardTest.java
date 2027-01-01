package cc.wecraft.octant.internal.data;

import cc.wecraft.octant.api.data.DataDomain;
import cc.wecraft.octant.api.data.DataException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataThreadGuardTest {

    private static final DataDomain DOMAIN = DataDomain.of("threadtest");

    @Test
    void parsesSupportedPolicies() {
        assertEquals(DataThreadGuard.Mode.OFF, DataThreadGuard.parse("off"));
        assertEquals(DataThreadGuard.Mode.WARN, DataThreadGuard.parse(" WARN "));
        assertEquals(DataThreadGuard.Mode.STRICT, DataThreadGuard.parse("strict"));
        assertThrows(DataException.class, () -> DataThreadGuard.parse(null));
        assertThrows(DataException.class, () -> DataThreadGuard.parse("   "));
        assertThrows(DataException.class, () -> DataThreadGuard.parse("async"));
    }

    @Test
    void primaryThreadIsAlwaysAllowed() {
        List<String> warnings = new ArrayList<>();
        Logger logger = capturingLogger(warnings);
        DataThreadGuard guard = new DataThreadGuard(DataThreadGuard.Mode.STRICT, () -> true, logger);
        guard.check("find", DOMAIN, "records");
        guard.check("save", DOMAIN, "records");
        assertTrue(warnings.isEmpty());
    }

    @Test
    void warnModeLogsOncePerRepositoryWithoutThrowing() {
        List<String> warnings = new ArrayList<>();
        Logger logger = capturingLogger(warnings);
        DataThreadGuard guard = new DataThreadGuard(DataThreadGuard.Mode.WARN, () -> false, logger);
        guard.check("find", DOMAIN, "records");
        guard.check("save", DOMAIN, "records");
        guard.check("delete", DOMAIN, "records");
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("threadtest/records"));
        assertTrue(warnings.get(0).contains("thread-check=warn"));
        assertTrue(warnings.get(0).contains("non-primary thread"));
    }

    @Test
    void strictModeThrowsWithActionableMessage() {
        Logger logger = capturingLogger(new ArrayList<>());
        DataThreadGuard guard = new DataThreadGuard(DataThreadGuard.Mode.STRICT, () -> false, logger);
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> guard.check("find", DOMAIN, "records"));
        assertTrue(error.getMessage().contains("threadtest/records find()"));
        assertTrue(error.getMessage().contains("thread-check=strict"));
    }

    @Test
    void offModeNeverLogsOrThrows() {
        List<String> warnings = new ArrayList<>();
        Logger logger = capturingLogger(warnings);
        DataThreadGuard guard = new DataThreadGuard(DataThreadGuard.Mode.OFF, () -> false, logger);
        guard.check("find", DOMAIN, "records");
        guard.check("save", DOMAIN, "records");
        assertTrue(warnings.isEmpty());
    }

    private static Logger capturingLogger(List<String> warnings) {
        Logger logger = Logger.getLogger("DataThreadGuardTest-" + System.nanoTime());
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                warnings.add(record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        return logger;
    }
}
