package com.ying.iptv.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AspectRatioPolicyTest {

    @Test
    public void autoCropsFourThreeAndFitsSixteenNine() {
        assertTrue(AspectRatioPolicy.isFourThree(720, 576));
        assertFalse(AspectRatioPolicy.isFourThree(1920, 1080));
        assertEquals(AspectRatioPolicy.RESIZE_ZOOM,
                AspectRatioPolicy.resizeMode(AspectRatioPolicy.MODE_AUTO, 720, 576));
        assertEquals(AspectRatioPolicy.RESIZE_FIT,
                AspectRatioPolicy.resizeMode(AspectRatioPolicy.MODE_AUTO, 1920, 1080));
    }

    @Test
    public void explicitModesOverrideAutoDetection() {
        assertEquals(AspectRatioPolicy.RESIZE_FIT,
                AspectRatioPolicy.resizeMode(AspectRatioPolicy.MODE_FIT, 720, 576));
        assertEquals(AspectRatioPolicy.RESIZE_FILL,
                AspectRatioPolicy.resizeMode(AspectRatioPolicy.MODE_FILL, 1920, 1080));
        assertEquals(AspectRatioPolicy.RESIZE_ZOOM,
                AspectRatioPolicy.resizeMode(AspectRatioPolicy.MODE_ZOOM, 1920, 1080));
    }

    @Test
    public void invalidModeFallsBackToAuto() {
        assertEquals(AspectRatioPolicy.MODE_AUTO, AspectRatioPolicy.normalizeMode(99));
        assertEquals(AspectRatioPolicy.RESIZE_FIT,
                AspectRatioPolicy.resizeMode(99, 1920, 1080));
    }
}
