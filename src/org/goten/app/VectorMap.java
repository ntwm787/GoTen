package org.goten.app;

import android.content.Context;
import java.io.File;
import org.mapsforge.core.graphics.Paint;
import org.mapsforge.core.model.LatLong;
import org.mapsforge.map.android.graphics.AndroidGraphicFactory;
import org.mapsforge.map.android.util.AndroidUtil;
import org.mapsforge.map.android.view.MapView;
import org.mapsforge.map.layer.cache.InMemoryTileCache;
import org.mapsforge.map.layer.hills.DemFolderFS;
import org.mapsforge.map.layer.hills.HillsRenderConfig;
import org.mapsforge.map.layer.hills.MemoryCachingHgtReaderTileSource;
import org.mapsforge.map.layer.hills.SimpleShadingAlgorithm;
import org.mapsforge.map.layer.renderer.TileRendererLayer;
import org.mapsforge.map.layer.overlay.FixedPixelCircle;
import org.mapsforge.map.reader.MapFile;
import org.mapsforge.map.reader.header.MapFileException;
import org.mapsforge.map.rendertheme.internal.MapsforgeThemes;

final class VectorMap {
    private VectorMap() {}

    static void validate(File file) {
        MapFile data = new MapFile(file);
        data.close();
    }

    static MapView open(Context context, File file, Coordinates point, byte zoom) {
        if (!file.isFile()) return null;
        MapFile data;
        try {
            data = new MapFile(file);
        } catch (MapFileException invalid) {
            return null;
        }
        LatLong pin = new LatLong(point.latitude, point.longitude);
        if (!data.boundingBox().contains(pin)) {
            data.close();
            return null;
        }
        AndroidGraphicFactory.createInstance(context.getApplicationContext());
        MapView view = new MapView(context);
        view.setClickable(true);
        view.setBuiltInZoomControls(true);
        view.setCenter(pin);
        view.setZoomLevel(zoom);
        InMemoryTileCache cache = new InMemoryTileCache(48);
        File terrain = new File(context.getFilesDir(), "terrain");
        TileRendererLayer layer;
        if (terrain.isDirectory() && context.getSharedPreferences("map_settings", Context.MODE_PRIVATE)
                .getBoolean("hillshade", false)) {
            HillsRenderConfig hills = new HillsRenderConfig(new MemoryCachingHgtReaderTileSource(
                    new DemFolderFS(terrain), new SimpleShadingAlgorithm(), AndroidGraphicFactory.INSTANCE));
            hills.indexOnThread();
            layer = new TileRendererLayer(cache, data, view.getModel().mapViewPosition, false, true, false,
                    AndroidGraphicFactory.INSTANCE, hills) {
                @Override public void onDestroy() {
                    super.onDestroy();
                    hills.interruptAndDestroy();
                }
            };
            layer.setXmlRenderTheme(MapsforgeThemes.DEFAULT);
        } else {
            layer = AndroidUtil.createTileRendererLayer(cache, view.getModel().mapViewPosition, data, MapsforgeThemes.DEFAULT);
        }
        view.getLayerManager().getLayers().add(layer);
        Paint fill = AndroidGraphicFactory.INSTANCE.createPaint();
        fill.setColor(0xffdf6020);
        view.getLayerManager().getLayers().add(new FixedPixelCircle(pin, 9, fill, null));
        return view;
    }
}
