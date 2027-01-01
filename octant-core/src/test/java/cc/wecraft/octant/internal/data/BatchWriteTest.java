package cc.wecraft.octant.internal.data;

import cc.wecraft.octant.api.data.DataDomain;
import cc.wecraft.octant.api.data.DataException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证写线程把队列合并成有界事务批次，且顺序、回调、flush 与关闭语义不变。 */
class BatchWriteTest {

    private static final DataDomain DOMAIN = DataDomain.of("batchtest");
    private static final DataDomain OTHER = DataDomain.of("batchother");

    @Test
    void coalescesQueuedWritesIntoBoundedOrderedBatches() throws Exception {
        FakeStorage storage = new FakeStorage();
        storage.blockFirstBatch();
        SimpleDataService service = newService(storage);
        try {
            AtomicInteger callbacks = new AtomicInteger();
            int total = SimpleDataService.WRITE_BATCH_SIZE + 44;
            for (int i = 0; i < total; i++) {
                if (i == 17) {
                    service.deleteEntry(DOMAIN, "records", "id-0016", callbacks::incrementAndGet);
                } else {
                    service.writeEntry(DOMAIN, "records", String.format("id-%04d", i),
                            "payload-" + i, callbacks::incrementAndGet);
                }
            }
            assertTrue(storage.firstEntered.await(5, TimeUnit.SECONDS));
            assertTrue(storage.recordedBatches.isEmpty(), "first batch must still be blocked");
            storage.releaseFirst.countDown();
            service.flush();

            List<DataStorage.WriteOperation> flattened = storage.flattened();
            assertEquals(total, flattened.size());
            assertEquals(total, callbacks.get());
            assertEquals("id-0000", flattened.get(0).entryId());
            assertEquals("payload-0", flattened.get(0).payload());
            assertFalse(flattened.get(0).delete());
            assertTrue(flattened.get(17).delete());
            assertEquals("id-0016", flattened.get(17).entryId());
            assertEquals(String.format("id-%04d", total - 1), flattened.get(total - 1).entryId());
            assertTrue(flattened.stream().allMatch(op -> op.domain() == DOMAIN));
            for (List<DataStorage.WriteOperation> batch : storage.recordedBatches) {
                assertTrue(batch.size() >= 1 && batch.size() <= SimpleDataService.WRITE_BATCH_SIZE,
                        "batch size out of range: " + batch.size());
            }
            assertTrue(storage.recordedBatches.stream().anyMatch(batch -> batch.size() > 1),
                    "queued writes should coalesce into at least one multi-row batch");
            assertTrue(storage.recordedBatches.size() <= 3,
                    "expected at most first + two bounded batches, got " + storage.recordedBatches.size());
        } finally {
            service.close();
        }
    }

    @Test
    void failedBatchPropagatesThroughFlushAndStillRunsCallbacks() {
        FakeStorage storage = new FakeStorage();
        storage.failWhenPayloadEquals = "bad";
        SimpleDataService service = newService(storage);
        try {
            AtomicInteger callbacks = new AtomicInteger();
            service.writeEntry(DOMAIN, "records", "good-before", "ok", callbacks::incrementAndGet);
            service.writeEntry(DOMAIN, "records", "poison", "bad", callbacks::incrementAndGet);
            DataException domainError = assertThrows(DataException.class, () -> service.store(DOMAIN).flush());
            assertTrue(domainError.getMessage().contains("one or more data writes failed in domain " + DOMAIN),
                    domainError.getMessage());
            assertEquals(2, callbacks.get(), "both failed-batch callbacks must run to clear cache pending state");
            DataException globalError = assertThrows(DataException.class, service::flush);
            assertTrue(globalError.getMessage().contains("one or more data writes failed"),
                    globalError.getMessage());

            service.writeEntry(DOMAIN, "records", "good-after", "ok2", callbacks::incrementAndGet);
            service.flush();
            assertEquals(3, callbacks.get());
            List<DataStorage.WriteOperation> flatten = storage.flattened();
            assertEquals(3, flatten.size());
            assertTrue(flatten.stream().anyMatch(op -> "poison".equals(op.entryId())));
        } finally {
            service.close();
        }
    }

    @Test
    void domainFlushWaitsOnlyForItsOwnQueuedWritesAndCloseDrains() throws Exception {
        FakeStorage storage = new FakeStorage();
        SimpleDataService service = newService(storage);
        try {
            for (int i = 0; i < 10; i++) {
                service.writeEntry(i % 2 == 0 ? DOMAIN : OTHER, "records", "id-" + i, "v" + i);
            }
            service.store(DOMAIN).flush();
            service.store(OTHER).flush();
            assertEquals(10, storage.flattened().size());
            service.close();
            List<DataStorage.WriteOperation> afterClose = storage.flattened();
            assertEquals(10, afterClose.size());
            assertThrows(DataException.class, () -> service.store(DOMAIN));
        } finally {
            service.close();
        }
    }

    private static SimpleDataService newService(FakeStorage storage) {
        Logger logger = Logger.getLogger("BatchWriteTest-" + System.nanoTime());
        logger.setUseParentHandlers(false);
        DataThreadGuard guard = new DataThreadGuard(DataThreadGuard.Mode.OFF, () -> true, logger);
        return new SimpleDataService(logger, storage, 0, guard);
    }

    private static final class FakeStorage implements DataStorage {

        private final List<List<DataStorage.WriteOperation>> recordedBatches =
                Collections.synchronizedList(new ArrayList<>());
        private final CountDownLatch firstEntered = new CountDownLatch(1);
        private final CountDownLatch releaseFirst = new CountDownLatch(1);
        private final AtomicBoolean block = new AtomicBoolean();
        private volatile boolean failedOnce;
        private volatile String failWhenPayloadEquals;

        void blockFirstBatch() {
            block.set(true);
        }

        List<DataStorage.WriteOperation> flattened() {
            List<DataStorage.WriteOperation> all = new ArrayList<>();
            synchronized (recordedBatches) {
                for (List<DataStorage.WriteOperation> batch : recordedBatches) {
                    all.addAll(batch);
                }
            }
            return all;
        }

        @Override
        public void writeBatch(List<DataStorage.WriteOperation> operations) {
            if (block.compareAndSet(true, false)) {
                firstEntered.countDown();
                try {
                    if (!releaseFirst.await(5, TimeUnit.SECONDS)) {
                        throw new DataException("test gate timeout");
                    }
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new DataException("test gate interrupted", error);
                }
            }
            String fail = failWhenPayloadEquals;
            if (fail != null && !failedOnce
                    && operations.stream().anyMatch(op -> fail.equals(op.payload()))) {
                failedOnce = true;
                recordedBatches.add(List.copyOf(operations));
                throw new DataException("simulated batch failure");
            }
            recordedBatches.add(List.copyOf(operations));
        }

        @Override
        public String description() {
            return "fake";
        }

        @Override
        public void migrate() {
        }

        @Override
        public Optional<String> readEntry(DataDomain domain, String repository, String entryId) {
            return Optional.empty();
        }

        @Override
        public List<SimpleDataService.Row> readRepository(DataDomain domain, String repository) {
            return List.of();
        }

        @Override
        public void writeEntry(DataDomain domain, String repository, String entryId, String payload) {
            throw new UnsupportedOperationException("writeBatch should be used");
        }

        @Override
        public void deleteEntry(DataDomain domain, String repository, String entryId) {
            throw new UnsupportedOperationException("writeBatch should be used");
        }

        @Override
        public void close() {
        }
    }
}
