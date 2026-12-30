package com.myvideo;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.util.Log;

import java.io.File;
import java.nio.ByteBuffer;

/**
 * 尽力把 ts / 分片拼合产物重封装为 mp4（容器转换，不重新编码）。
 * 走系统 MediaExtractor 解容器 + MediaMuxer 写 mp4；编码不支持或解析失败时返回 false，
 * 由调用方回退保留原 .ts。
 */
public class Mp4Muxer {

    private static final String TAG = "Mp4Muxer";

    public static boolean remux(String srcPath, String dstPath) {
        MediaExtractor ex = null;
        MediaMuxer muxer = null;
        try {
            ex = new MediaExtractor();
            ex.setDataSource(srcPath);
            int trackCount = ex.getTrackCount();
            if (trackCount == 0) {
                return false;
            }

            muxer = new MediaMuxer(dstPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int[] map = new int[trackCount];
            int muxed = 0;
            for (int i = 0; i < trackCount; i++) {
                MediaFormat fmt = ex.getTrackFormat(i);
                String mime = fmt.getString(MediaFormat.KEY_MIME);
                if (mime == null) {
                    map[i] = -1;
                    continue;
                }
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    map[i] = muxer.addTrack(fmt);
                    muxed++;
                } else {
                    map[i] = -1;
                }
            }
            if (muxed == 0) {
                return false;
            }
            muxer.start();

            ByteBuffer buf = ByteBuffer.allocateDirect(2 * 1024 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                int trackIdx = ex.getSampleTrackIndex();
                if (trackIdx < 0) {
                    break;
                }
                int sz = ex.readSampleData(buf, 0);
                if (sz < 0) {
                    break;
                }
                info.offset = 0;
                info.size = sz;
                info.presentationTimeUs = ex.getSampleTime();
                info.flags = ex.getSampleFlags();
                muxer.writeSampleData(map[trackIdx], buf, info);
                ex.advance();
            }

            muxer.stop();
            muxer.release();
            muxer = null;
            ex.release();
            ex = null;

            File dst = new File(dstPath);
            return dst.exists() && dst.length() > 0;
        } catch (Throwable t) {
            Log.w(TAG, "remux fail", t);
            try {
                new File(dstPath).delete();
            } catch (Exception ignored) {
            }
            return false;
        } finally {
            if (muxer != null) {
                try {
                    muxer.release();
                } catch (Exception ignored) {
                }
            }
            if (ex != null) {
                try {
                    ex.release();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
