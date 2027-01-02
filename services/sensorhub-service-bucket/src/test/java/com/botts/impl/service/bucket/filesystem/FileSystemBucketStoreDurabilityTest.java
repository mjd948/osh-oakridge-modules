package com.botts.impl.service.bucket.filesystem;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class FileSystemBucketStoreDurabilityTest {

    @Test
    public void retriesParentBarrierForEveryNestedObjectDirectory() throws Exception {
        Path temporary = Files.createTempDirectory("bucket-directory-durability-");
        try {
            Path bucket = Files.createDirectory(temporary.resolve("videos"));
            Path target = bucket.resolve("year/month/day");
            Set<Path> durableEntries = new HashSet<>();
            List<Path> forcedDirectories = new ArrayList<>();
            AtomicBoolean failSecondBarrier = new AtomicBoolean(true);

            IOException failure = assertThrows(IOException.class,
                    () -> FileSystemBucketStore.createObjectParentDirectoriesDurably(
                            bucket, target, durableEntries, directory -> {
                                forcedDirectories.add(directory);
                                if (directory.equals(bucket.resolve("year"))
                                        && failSecondBarrier.getAndSet(false)) {
                                    throw new IOException("injected directory barrier failure");
                                }
                            }));
            assertTrue(failure.getMessage().contains("injected"));
            assertTrue(Files.isDirectory(bucket.resolve("year/month")));
            assertFalse(Files.exists(target));

            FileSystemBucketStore.createObjectParentDirectoriesDurably(
                    bucket, target, durableEntries, forcedDirectories::add);

            assertEquals(List.of(
                    bucket,
                    bucket.resolve("year"),
                    bucket.resolve("year"),
                    bucket.resolve("year/month")), forcedDirectories);
            assertTrue(Files.isDirectory(target));
        } finally {
            try (var paths = Files.walk(temporary)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList())
                    Files.deleteIfExists(path);
            }
        }
    }

    @Test
    public void concurrentPutObjectWithIdenticalFilenameIsAtomicAndNeverDeletesWinner() throws Exception {
        Path temporary = Files.createTempDirectory("bucket-concurrent-put-");
        try {
            FileSystemBucketStore store = new FileSystemBucketStore(temporary);
            store.createBucket("adjudication");

            int threads = 12;
            int iterationsPerThread = 25;
            java.util.concurrent.CountDownLatch startGate = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
            List<java.util.concurrent.Future<Void>> futures = new ArrayList<>();
            try {
                for (int t = 0; t < threads; t++) {
                    final int workerId = t;
                    futures.add(pool.submit(() -> {
                        startGate.await();
                        for (int i = 0; i < iterationsPerThread; i++) {
                            byte[] payload = ("<RadInstrumentData worker=\"" + workerId + "\" iter=\"" + i + "\"/>")
                                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                            store.putObject("adjudication", "shared-sample.n42",
                                    new java.io.ByteArrayInputStream(payload),
                                    java.util.Map.of("Content-Type", "application/xml"));
                        }
                        return null;
                    }));
                }
                startGate.countDown();
                for (var future : futures) {
                    future.get(30, java.util.concurrent.TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }

            assertTrue("Target object must exist after concurrent identical-filename uploads",
                    store.objectExists("adjudication", "shared-sample.n42"));
            try (var in = store.getObject("adjudication", "shared-sample.n42")) {
                String content = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                assertTrue("Winner content must be intact XML without partial truncation: " + content,
                        content.startsWith("<RadInstrumentData worker=\"") && content.endsWith("\"/>"));
            }
            try (var paths = Files.walk(temporary)) {
                long leftoverPartials = paths
                        .filter(p -> p.getFileName().toString().startsWith(".partial-put-"))
                        .count();
                assertEquals("Zero .partial-put- temp files must remain", 0L, leftoverPartials);
            }
        } finally {
            try (var paths = Files.walk(temporary)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList())
                    Files.deleteIfExists(path);
            }
        }
    }
}
