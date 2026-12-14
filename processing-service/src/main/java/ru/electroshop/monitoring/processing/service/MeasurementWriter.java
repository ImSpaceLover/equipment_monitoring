package ru.electroshop.monitoring.processing.service;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.electroshop.monitoring.processing.config.ProcessingProperties;
import ru.electroshop.monitoring.processing.repository.MeasurementJdbcRepository;
import ru.electroshop.monitoring.processing.repository.MeasurementJdbcRepository.Row;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Batched storage of raw samples in measurement: flushed when 500 rows are buffered or every second. While the
 * database is unavailable rows are kept in a bounded buffer (oldest dropped beyond processing.max-buffer) and the
 * flush is retried; rows rejected by the database (data errors) are dropped one by one.
 */
@Service
public class MeasurementWriter {
    private static final Logger log = LoggerFactory.getLogger(MeasurementWriter.class);
    private final MeasurementJdbcRepository repo;
    private final StorageHealth health;
    private final int batchSize;
    private final int maxBuffer;
    private final ArrayDeque<Row> buffer = new ArrayDeque<>();
    private final ReentrantLock flushLock = new ReentrantLock();
    private final AtomicBoolean flushRequested = new AtomicBoolean();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "measurement-writer");
        t.setDaemon(true);
        return t;
    });
    private long dropped;
    private long written;

    public MeasurementWriter(MeasurementJdbcRepository repo, StorageHealth health, ProcessingProperties props) {
        this.repo = repo;
        this.health = health;
        this.batchSize = props.batchSize();
        this.maxBuffer = props.maxBuffer();
    }

    public void add(Row row) {
        boolean full;
        synchronized (buffer) {
            if (buffer.size() >= maxBuffer) {
                buffer.pollFirst();
                dropped++;
                if (dropped % 1000 == 1) {
                    log.error("Measurement buffer full ({} rows): {} oldest rows dropped", maxBuffer, dropped);
                }
            }
            buffer.addLast(row);
            full = buffer.size() >= batchSize;
        }
        if (full && flushRequested.compareAndSet(false, true)) {
            executor.execute(() -> {
                flushRequested.set(false);
                flush();
            });
        }
    }

    @Scheduled(fixedDelayString = "${processing.flush-ms:1000}")
    public void scheduledFlush() {
        flush();
    }

    /** Writes the buffered rows in batches; returns the number of rows written. */
    public int flush() {
        if (!flushLock.tryLock()) {
            return 0;
        }
        int total = 0;
        try {
            while (true) {
                List<Row> batch = new ArrayList<>(batchSize);
                synchronized (buffer) {
                    var it = buffer.iterator();
                    while (it.hasNext() && batch.size() < batchSize) {
                        batch.add(it.next());
                    }
                }
                if (batch.isEmpty()) {
                    break;
                }
                try {
                    repo.insertBatch(batch);
                } catch (DataIntegrityViolationException | BadSqlGrammarException e) {
                    insertOneByOne(batch);
                } catch (Exception e) {
                    health.error("measurement, " + bufferSize() + " строк в буфере", e);
                    break;
                }
                removeFirst(batch.size());
                total += batch.size();
                written += batch.size();
                health.ok();
                if (batch.size() < batchSize) {
                    break;
                }
            }
        } finally {
            flushLock.unlock();
        }
        return total;
    }

    private void insertOneByOne(List<Row> batch) {
        for (Row r : batch) {
            try {
                repo.insert(r);
            } catch (DataIntegrityViolationException | BadSqlGrammarException e) {
                dropped++;
                log.warn("Measurement row dropped {}: {}", r, e.getMostSpecificCause().getMessage());
            }
        }
    }

    private void removeFirst(int n) {
        synchronized (buffer) {
            for (int i = 0; i < n && !buffer.isEmpty(); i++) {
                buffer.pollFirst();
            }
        }
    }

    public int bufferSize() {
        synchronized (buffer) {
            return buffer.size();
        }
    }

    public long written() {
        return written;
    }

    @PreDestroy
    public void shutdown() {
        try {
            flush();
        } catch (Exception e) {
            log.warn("Final measurement flush failed: {}", e.toString());
        }
        executor.shutdownNow();
    }
}
