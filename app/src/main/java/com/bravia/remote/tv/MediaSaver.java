package com.bravia.remote.tv;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.OutputStream;

/**
 * Saves screenshots & TV recordings directly into the phone's MediaStore gallery
 * (zero storage permissions needed on Android 10-17!).
 */
public final class MediaSaver {
    private MediaSaver() {}

    public static Uri saveScreenshot(Context context, byte[] pngBytes, String displayName) throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, displayName);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Universal TV Remote");
            values.put(MediaStore.Images.Media.IS_PENDING, 1);
        }
        ContentResolver cr = context.getContentResolver();
        Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new Exception("Unable to create gallery image");
        try (OutputStream out = cr.openOutputStream(uri)) {
            if (out == null) throw new Exception("Unable to open image stream");
            out.write(pngBytes);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear();
            values.put(MediaStore.Images.Media.IS_PENDING, 0);
            cr.update(uri, values, null, null);
        }
        return uri;
    }

    public static Uri createVideoEntry(Context context, String displayName) throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME, displayName);
        values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Universal TV Remote");
            values.put(MediaStore.Video.Media.IS_PENDING, 1);
        }
        Uri uri = context.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new Exception("Unable to create gallery video");
        return uri;
    }

    public static void finalizeVideoEntry(Context context, Uri uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Video.Media.IS_PENDING, 0);
            context.getContentResolver().update(uri, values, null, null);
        }
    }

    public static Uri saveDownload(Context context, String displayName, String mimeType, WriteAction action) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, displayName);
            values.put(MediaStore.Downloads.MIME_TYPE, mimeType == null ? "application/octet-stream" : mimeType);
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Universal TV Remote");
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            ContentResolver cr = context.getContentResolver();
            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new Exception("Unable to create file in Downloads");
            try (OutputStream out = cr.openOutputStream(uri)) {
                if (out == null) throw new Exception("Unable to open Downloads stream");
                action.writeTo(out);
            }
            values.clear();
            values.put(MediaStore.Downloads.IS_PENDING, 0);
            cr.update(uri, values, null, null);
            return uri;
        }
        java.io.File dir = new java.io.File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Universal TV Remote");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new Exception("Unable to create Downloads folder");
        }
        java.io.File outFile = new java.io.File(dir, displayName);
        try (OutputStream out = new java.io.FileOutputStream(outFile)) {
            action.writeTo(out);
        }
        return Uri.fromFile(outFile);
    }

    public interface WriteAction {
        void writeTo(OutputStream out) throws Exception;
    }
}
