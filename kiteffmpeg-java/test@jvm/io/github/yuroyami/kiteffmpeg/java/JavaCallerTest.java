package io.github.yuroyami.kiteffmpeg.java;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.yuroyami.kiteffmpeg.CutResult;
import io.github.yuroyami.kiteffmpeg.FFmpegError;
import io.github.yuroyami.kiteffmpeg.FFmpegException;
import io.github.yuroyami.kiteffmpeg.FittedTranscode;
import io.github.yuroyami.kiteffmpeg.MediaSource;
import io.github.yuroyami.kiteffmpeg.StreamInfo;
import io.github.yuroyami.kiteffmpeg.TagWrite;
import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Every call of the module from Java source, as a Java application writes them. */
class JavaCallerTest {
    @TempDir
    Path folder;

    private String path(String name) {
        return folder.resolve(name).toString();
    }

    /** A film from the ffmpeg program of this machine. */
    private String film(String name, String size, int seconds) throws IOException, InterruptedException {
        String output = path(name);
        Process process = new ProcessBuilder(
                "ffmpeg", "-v", "error", "-nostdin", "-y", "-f", "lavfi", "-i", "testsrc2=s=" + size + ":r=25:d=" + seconds,
                "-f", "lavfi", "-i", "sine=r=48000:d=" + seconds, "-c:v", "mpeg4", "-g", "25", "-c:a", "aac", output)
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertEquals(0, process.waitFor());
        return output;
    }

    private static double seconds(String file) {
        try (MediaSource source = MediaSource.Companion.open(file)) {
            return source.getDurationMicros() / 1e6;
        }
    }

    private static StreamInfo video(String file) {
        try (MediaSource source = MediaSource.Companion.open(file)) {
            return source.getPrimaryVideo();
        }
    }

    @Test
    void transcodesWithAFilterAndReportsProgress() throws Exception {
        String output = path("small.mp4");
        List<MediaProgress> reports = new ArrayList<>();
        KiteMedia.transcode(film("film.mp4", "320x240", 4), output)
                .video(VideoSettings.of(VideoCodec.MPEG4).maxSize(160, 160).bitrate(400_000).frameRate(10))
                .videoFilter("crop=240:240")
                .audio(AudioSettings.of(AudioCodec.AAC).channels(2).bitrate(96_000))
                .audioFilter("volume=0.5")
                .startAt(Duration.ofSeconds(1))
                .endAt(Duration.ofMillis(3_000))
                .tag("title", "Made in Java")
                .onProgress(reports::add)
                .run();
        assertEquals(2.0, seconds(output), 0.1);
        assertEquals(160, video(output).getVideo().getWidth());
        assertEquals(160, video(output).getVideo().getHeight());
        assertEquals(1.0, reports.get(reports.size() - 1).getFraction());
        assertEquals("Made in Java", KiteMedia.readTags(output).run().getMetadata().get("title"));
    }

    @Test
    void transcodesToASize() throws Exception {
        String output = path("fitted.mp4");
        FittedTranscode made = KiteMedia.transcode(film("film.mp4", "320x240", 4), output)
                .video(VideoCodec.MPEG4).audio(AudioCodec.AAC).toSize(200_000).start().get(60, TimeUnit.SECONDS);
        assertEquals(new File(output).length(), made.getSizeBytes());
        assertTrue(made.getSizeBytes() <= 200_000);
    }

    @Test
    void remuxesAndCuts() throws Exception {
        String output = path("cut.mkv");
        KiteMedia.remux(film("film.mp4", "160x120", 4), output).startAt(Duration.ofSeconds(1)).endAt(Duration.ofSeconds(3)).streams(0).run();
        assertEquals(2.0, seconds(output), 0.1);
    }

    @Test
    void cutsAtTheExactPicture() throws Exception {
        String film = path("keyframes.mp4");
        KiteMedia.transcode(film("film.mp4", "160x120", 4), film).video(VideoCodec.MPEG4).run();
        String output = path("exact.mp4");
        CutResult made = KiteMedia.cut(film, output).startAt(Duration.ofMillis(1200)).endAt(Duration.ofMillis(3200)).run();
        assertTrue(made.getPicturesCopied() > made.getPicturesEncoded(), made.toString());
        assertEquals(2.0, seconds(output), 0.1);
    }

    @Test
    void joinsClips() throws Exception {
        String one = film("one.mp4", "160x120", 2);
        String other = film("other.mp4", "120x160", 2);
        String copied = path("copied.mp4");
        KiteMedia.join(List.of(one, one), copied).run();
        assertEquals(4.0, seconds(copied), 0.1);

        String encoded = path("encoded.mp4");
        KiteMedia.join(List.of(one, other), encoded).video(VideoSettings.of(VideoCodec.MPEG4)).audio(AudioSettings.of(AudioCodec.AAC))
                .crossFade(Duration.ofMillis(500)).run();
        assertEquals(3.5, seconds(encoded), 0.1);

        FFmpegException refusal = assertThrows(FFmpegException.class, () -> KiteMedia.join(List.of(one, other), copied).run());
        assertInstanceOf(FFmpegError.InputsDiffer.class, refusal.getError());
        assertThrows(IllegalArgumentException.class, () -> KiteMedia.join(List.of(one, one), copied).crop().run());
    }

    @Test
    void savesAThumbnail() throws Exception {
        String output = path("thumb.png");
        byte[] image = KiteMedia.thumbnail(film("film.mp4", "320x240", 2)).at(Duration.ofSeconds(1)).maxSize(80, 80).format(ImageFormat.PNG).saveTo(output).run();
        assertEquals((byte) 0x89, image[0]);
        assertEquals(image.length, Files.size(Path.of(output)));
        assertEquals(80, video(output).getVideo().getWidth());
    }

    @Test
    void editsTags() throws Exception {
        String film = film("film.mp4", "160x120", 1);
        assertEquals(TagWrite.InPlace, KiteMedia.editTags(film).set("title", "One").set("artist", "Two").run());
        KiteMedia.editTags(film).remove("artist").run();
        assertEquals("One", KiteMedia.readTags(film).run().getMetadata().get("title"));
        assertFalse(KiteMedia.readTags(film).run().getMetadata().containsKey("artist"));
    }

    @Test
    void aFailureHasItsType() {
        FFmpegException failure = assertThrows(FFmpegException.class, () -> KiteMedia.remux(path("nothing.mp4"), path("out.mkv")).run());
        assertInstanceOf(FFmpegError.FileNotFound.class, failure.getError());
        CompletableFuture<Void> future = KiteMedia.remux(path("nothing.mp4"), path("out.mkv")).start();
        assertInstanceOf(FFmpegException.class, assertThrows(CompletionException.class, future::join).getCause());
    }

    @Test
    void aCancelStopsTheWorkAndRemovesTheFile() throws Exception {
        String output = path("cancelled.mkv");
        String film = film("film.mp4", "640x480", 20);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        CompletableFuture<Void> future = KiteMedia.transcode(film, output).video(VideoCodec.MPEG4).onProgress(progress -> {
            started.countDown();
            try {
                goOn.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException interrupt) {
                Thread.currentThread().interrupt();
            }
        }).start();
        assertTrue(started.await(30, TimeUnit.SECONDS));
        assertTrue(new File(output).exists());
        assertTrue(future.cancel(true));
        goOn.countDown();
        assertThrows(CancellationException.class, future::join);
        for (int tries = 0; tries < 300 && new File(output).exists(); tries++) Thread.sleep(50);
        assertFalse(new File(output).exists());
    }

    /** An export that starts again with other settings writes to the file of the one that it cancelled. */
    @Test
    void aNewTaskKeepsItsFileAfterACancel() throws Exception {
        String output = path("again.mkv");
        String film = film("film.mp4", "640x480", 20);
        String small = film("small.mp4", "160x120", 1);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        CompletableFuture<Void> first = KiteMedia.transcode(film, output).video(VideoCodec.MPEG4).onProgress(progress -> {
            started.countDown();
            try {
                goOn.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException interrupt) {
                Thread.currentThread().interrupt();
            }
        }).start();
        assertTrue(started.await(30, TimeUnit.SECONDS));
        first.cancel(true);
        CompletableFuture<Void> second = KiteMedia.remux(small, output).start();
        Thread.sleep(300);
        assertFalse(second.isDone());
        goOn.countDown();
        second.get(30, TimeUnit.SECONDS);
        Thread.sleep(300);
        assertEquals(1.0, seconds(output), 0.1);
    }

    @Test
    void aTimeLimitStopsTheWork() throws Exception {
        String output = path("late.mkv");
        String film = film("film.mp4", "640x480", 20);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        CompletableFuture<Void> future = KiteMedia.transcode(film, output).video(VideoCodec.MPEG4).onProgress(progress -> {
            started.countDown();
            try {
                // The work cannot end before the limit does, however fast the machine is.
                goOn.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException interrupt) {
                Thread.currentThread().interrupt();
            }
        }).start();
        assertTrue(started.await(30, TimeUnit.SECONDS));
        future.orTimeout(1, TimeUnit.MILLISECONDS);
        assertThrows(CompletionException.class, future::join);
        goOn.countDown();
        for (int tries = 0; tries < 300 && new File(output).exists(); tries++) Thread.sleep(50);
        assertFalse(new File(output).exists());
    }

    /** A server that takes the call and says nothing. */
    @Test
    void anInterruptEndsAThumbnailThatWaits() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Throwable[] thrown = new Throwable[1];
            Thread worker = new Thread(() -> {
                try {
                    KiteMedia.thumbnail("tcp://127.0.0.1:" + server.getLocalPort()).run();
                } catch (Throwable failure) {
                    thrown[0] = failure;
                }
            });
            worker.start();
            try (Socket silent = server.accept()) {
                Thread.sleep(200);
                worker.interrupt();
                worker.join(10_000);
                assertFalse(worker.isAlive());
            }
            assertInstanceOf(CancellationException.class, thrown[0]);
        }
    }

    @Test
    void aListenerMovesToTheTaskWithASize() throws Exception {
        List<MediaProgress> reports = new ArrayList<>();
        KiteMedia.transcode(film("film.mp4", "160x120", 2), path("fitted.mp4")).video(VideoCodec.MPEG4).onProgress(reports::add).toSize(200_000).run();
        assertFalse(reports.isEmpty());
    }

    @Test
    void namesTheFormatsOfAStream() throws Exception {
        String film = film("film.mp4", "160x120", 1);
        assertEquals("mpeg4", KiteMedia.codecOf(video(film)));
        assertEquals("yuv420p", KiteMedia.pixelFormatOf(video(film)));
        assertNull(KiteMedia.sampleFormatOf(video(film)));
        FFmpegException failure = assertThrows(FFmpegException.class, () -> KiteMedia.thumbnail(film).saveTo(path("nothing/x.jpg")).run());
        assertInstanceOf(FFmpegError.Io.class, failure.getError());
    }

    @Test
    void anInterruptStopsABlockingCall() throws Exception {
        String output = path("interrupted.mkv");
        String film = film("film.mp4", "640x480", 20);
        CountDownLatch started = new CountDownLatch(1);
        Throwable[] thrown = new Throwable[1];
        Thread worker = new Thread(() -> {
            try {
                KiteMedia.transcode(film, output).video(VideoCodec.MPEG4).onProgress(progress -> started.countDown()).run();
            } catch (Throwable failure) {
                thrown[0] = failure;
            }
        });
        worker.start();
        assertTrue(started.await(30, TimeUnit.SECONDS));
        worker.interrupt();
        worker.join(30_000);
        assertInstanceOf(CancellationException.class, thrown[0]);
        for (int tries = 0; tries < 300 && new File(output).exists(); tries++) Thread.sleep(50);
        assertFalse(new File(output).exists());
    }
}
