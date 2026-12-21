package com.feurstagram.extension;

import android.content.ContentValues;
import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;

/**
 * Takes the sound out of a downloaded video, without re-encoding: the AAC track is
 * copied as is into an .m4a file in Music/Hinsta. Android has no MP3 encoder, so
 * the file is M4A, which every phone and player opens.
 */
final class AudioExtractor {

    private AudioExtractor() {}

    /** Runs off the main thread; returns the message to show. */
    static String extract(Context context, String videoUrl, String baseName) {
        File dir = new File(context.getCacheDir(), "hinsta_audio");
        dir.mkdirs();
        File video = new File(dir, "in.mp4");
        File audio = new File(dir, "out.m4a");
        MediaExtractor extractor = null;
        MediaMuxer muxer = null;
        try {
            download(videoUrl, video);
            extractor = new MediaExtractor();
            extractor.setDataSource(video.getAbsolutePath());
            int track = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    format = f;
                    break;
                }
            }
            if (track < 0) return "Este vídeo não tem áudio";
            extractor.selectTrack(track);
            muxer = new MediaMuxer(audio.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int out = muxer.addTrack(format);
            muxer.start();
            ByteBuffer buffer = ByteBuffer.allocate(1024 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                info.offset = 0;
                info.size = extractor.readSampleData(buffer, 0);
                if (info.size < 0) break;
                info.presentationTimeUs = extractor.getSampleTime();
                info.flags = (extractor.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                muxer.writeSampleData(out, buffer, info);
                extractor.advance();
            }
            muxer.stop();
            muxer.release();
            muxer = null;
            save(context, audio, baseName + ".m4a");
            return "Áudio salvo em Música/Hinsta";
        } catch (Throwable t) {
            return "Não consegui tirar o áudio: " + t.getClass().getSimpleName();
        } finally {
            try { if (muxer != null) muxer.release(); } catch (Throwable ignored) { }
            try { if (extractor != null) extractor.release(); } catch (Throwable ignored) { }
            video.delete();
            audio.delete();
        }
    }

    private static void download(String url, File to) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            c.disconnect();
        }
    }

    private static void save(Context context, File file, String name) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Audio.Media.DISPLAY_NAME, name);
            values.put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4");
            values.put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/Hinsta");
            Uri uri = context.getContentResolver().insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new java.io.IOException("no media entry");
            try (InputStream in = new FileInputStream(file);
                 OutputStream out = context.getContentResolver().openOutputStream(uri)) {
                copy(in, out);
            }
            return;
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Hinsta");
        dir.mkdirs();
        try (InputStream in = new FileInputStream(file); OutputStream out = new FileOutputStream(new File(dir, name))) {
            copy(in, out);
        }
    }

    private static void copy(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
}
