package com.ying.iptv.data;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
public class NasProgressTest {

    @Test
    public void remembersPositionPerMovie() {
        Prefs prefs = Prefs.get(RuntimeEnvironment.getApplication());
        prefs.setRemember(true);
        prefs.setNasPosition("//nas/media/a.mkv", 125000L);
        prefs.setNasPosition("//nas/media/b.mkv", 30000L);

        assertEquals(125000L, prefs.getNasPosition("//nas/media/a.mkv"));
        assertEquals(30000L, prefs.getNasPosition("//nas/media/b.mkv"));
        assertEquals(0L, prefs.getNasPosition("//nas/media/c.mkv"));
    }

    @Test
    public void zeroPositionClearsRecord() {
        Prefs prefs = Prefs.get(RuntimeEnvironment.getApplication());
        prefs.setRemember(true);
        prefs.setNasPosition("//nas/media/a.mkv", 125000L);
        prefs.setNasPosition("//nas/media/a.mkv", 0L);
        assertEquals(0L, prefs.getNasPosition("//nas/media/a.mkv"));
    }

    @Test
    public void rememberingDisabledNeverReturnsPosition() {
        Prefs prefs = Prefs.get(RuntimeEnvironment.getApplication());
        prefs.setRemember(false);
        prefs.setNasPosition("//nas/media/a.mkv", 125000L);
        assertEquals(0L, prefs.getNasPosition("//nas/media/a.mkv"));
    }
}
