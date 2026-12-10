package org.goten.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.*;
import android.view.View;
import java.io.File;

/** A pin centered over raster tiles in a local TMS MBTiles database. */
final class OfflineMap extends View {
    private final Bitmap[] tiles = new Bitmap[9];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private double offsetX;
    private double offsetY;
    private boolean covered;

    OfflineMap(Context context, File file, Coordinates pin) {
        super(context);
        setContentDescription("Offline map centered at " + pin.text());
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READONLY);
             Cursor levels = db.rawQuery("SELECT DISTINCT zoom_level FROM tiles WHERE zoom_level BETWEEN 0 AND 22 ORDER BY zoom_level DESC", null)) {
            while (levels.moveToNext()) {
                int size = 1 << levels.getInt(0);
                double latitude = Math.toRadians(Math.max(-85.051128, Math.min(85.051128, pin.latitude)));
                double x = ((pin.longitude + 180) / 360) * size;
                double y = (1 - Math.log(Math.tan(latitude) + 1 / Math.cos(latitude)) / Math.PI) * size / 2;
                int column = (int) Math.floor(x);
                int row = (int) Math.floor(y);
                Bitmap center = tile(db, levels.getInt(0), size, column, row);
                if (center == null) continue;
                offsetX = x - column;
                offsetY = y - row;
                for (int i = 0; i < tiles.length; i++) {
                    tiles[i] = i == 4 ? center : tile(db, levels.getInt(0), size,
                            column + i % 3 - 1, row + i / 3 - 1);
                }
                covered = true;
                break;
            }
        } catch (android.database.SQLException ignored) {
            // The caller displays an explanation when the import has no usable raster coverage.
        }
    }

    boolean hasCoverage() { return covered; }

    private static Bitmap tile(SQLiteDatabase db, int zoom, int size, int x, int y) {
        if (y < 0 || y >= size) return null;
        String[] args = {Integer.toString(zoom), Integer.toString((x + size) % size),
                Integer.toString(size - 1 - y)};
        try (Cursor result = db.rawQuery("SELECT tile_data FROM tiles WHERE zoom_level=? AND tile_column=? AND tile_row=? LIMIT 1", args)) {
            if (!result.moveToFirst()) return null;
            byte[] bytes = result.getBlob(0);
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.drawColor(0xff101a2c);
        float scale = Math.max(getWidth(), getHeight()) / 2f;
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        for (int i = 0; i < tiles.length; i++) {
            if (tiles[i] == null) continue;
            float x = cx + ((float) (i % 3 - 1 - offsetX)) * scale;
            float y = cy + ((float) (i / 3 - 1 - offsetY)) * scale;
            canvas.drawBitmap(tiles[i], null, new RectF(x, y, x + scale, y + scale), paint);
        }
        paint.setColor(Color.WHITE);
        canvas.drawCircle(cx, cy, 13, paint);
        paint.setColor(0xffdf6020);
        canvas.drawCircle(cx, cy, 10, paint);
    }
}
