package com.metallum.client.material.labpbr;

import com.mojang.blaze3d.platform.NativeImage;

/** Reload-time nearest-neighbor scaling for packed LabPBR data. */
final class LabPbrTextureResampler {
    private LabPbrTextureResampler() {}

    static NativeImage resizeStatic(NativeImage source, int targetWidth, int targetHeight) {
        NativeImage result = new NativeImage(NativeImage.Format.RGBA, targetWidth, targetHeight, true);
        try {
            copyScaledFrame(source, 0, 0, source.getWidth(), source.getHeight(),
                    result, 0, 0, targetWidth, targetHeight);
            return result;
        } catch (RuntimeException | Error failure) {
            result.close();
            throw failure;
        }
    }

    static NativeImage repeatStatic(NativeImage source, int targetFrameWidth, int targetFrameHeight,
                                    int targetColumns, int targetRows) {
        NativeImage result = new NativeImage(NativeImage.Format.RGBA,
                targetFrameWidth * targetColumns, targetFrameHeight * targetRows, true);
        try {
            for (int index = 0; index < targetColumns * targetRows; index++) {
                int x = index % targetColumns * targetFrameWidth;
                int y = index / targetColumns * targetFrameHeight;
                copyScaledFrame(source, 0, 0, source.getWidth(), source.getHeight(),
                        result, x, y, targetFrameWidth, targetFrameHeight);
            }
            return result;
        } catch (RuntimeException | Error failure) {
            result.close();
            throw failure;
        }
    }

    static NativeImage remapFrames(NativeImage source, int sourceFrameWidth, int sourceFrameHeight,
                                   int targetFrameWidth, int targetFrameHeight,
                                   int targetColumns, int targetRows) {
        if (sourceFrameWidth <= 0 || sourceFrameHeight <= 0
                || source.getWidth() % sourceFrameWidth != 0 || source.getHeight() % sourceFrameHeight != 0) {
            throw new IllegalArgumentException("LabPBR source sheet is not divisible into frames");
        }
        int sourceColumns = source.getWidth() / sourceFrameWidth;
        int sourceRows = source.getHeight() / sourceFrameHeight;
        if (sourceColumns * sourceRows != targetColumns * targetRows) {
            throw new IllegalArgumentException("LabPBR source and target frame counts differ");
        }
        NativeImage result = new NativeImage(NativeImage.Format.RGBA,
                targetFrameWidth * targetColumns, targetFrameHeight * targetRows, true);
        try {
            for (int index = 0; index < targetColumns * targetRows; index++) {
                int sourceX = index % sourceColumns * sourceFrameWidth;
                int sourceY = index / sourceColumns * sourceFrameHeight;
                int targetX = index % targetColumns * targetFrameWidth;
                int targetY = index / targetColumns * targetFrameHeight;
                copyScaledFrame(source, sourceX, sourceY, sourceFrameWidth, sourceFrameHeight,
                        result, targetX, targetY, targetFrameWidth, targetFrameHeight);
            }
            return result;
        } catch (RuntimeException | Error failure) {
            result.close();
            throw failure;
        }
    }

    static boolean isProportionalSheet(int sourceWidth, int sourceHeight,
                                       int baseSheetWidth, int baseSheetHeight,
                                       int targetColumns, int targetRows) {
        return targetColumns * targetRows > 1
                && sourceWidth % targetColumns == 0
                && sourceHeight % targetRows == 0
                && (long) sourceWidth * baseSheetHeight == (long) sourceHeight * baseSheetWidth;
    }

    private static void copyScaledFrame(NativeImage source, int sourceX, int sourceY,
                                        int sourceWidth, int sourceHeight, NativeImage target,
                                        int targetX, int targetY, int targetWidth, int targetHeight) {
        if (sourceWidth <= 0 || sourceHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) {
            throw new IllegalArgumentException("LabPBR frame dimensions must be positive");
        }
        for (int y = 0; y < targetHeight; y++) {
            int sy = sourceY + (int) ((long) y * sourceHeight / targetHeight);
            for (int x = 0; x < targetWidth; x++) {
                int sx = sourceX + (int) ((long) x * sourceWidth / targetWidth);
                target.setPixel(targetX + x, targetY + y, source.getPixel(sx, sy));
            }
        }
    }
}
