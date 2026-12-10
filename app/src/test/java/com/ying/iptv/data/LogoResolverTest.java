package com.ying.iptv.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LogoResolverTest {
    @Test public void cctvNamesMapToNumberedLogos() {
        assertTrue(LogoResolver.telecomLogoUrl("CCTV1综合", "http://logo.test/logos/").endsWith("/CCTV1.png"));
        assertTrue(LogoResolver.telecomLogoUrl("CCTV5+体育赛事", "http://logo.test/logos/").endsWith("/CCTV5%2B.png"));
        assertTrue(LogoResolver.telecomLogoUrl("CCTV13新闻", "http://logo.test/logos/").endsWith("/CCTV13.png"));
        assertTrue(LogoResolver.telecomLogoUrl("CCTV16 4K", "http://logo.test/logos/").endsWith("/CCTV16.png"));
        assertTrue(LogoResolver.telecomLogoUrl("CCTV4K超高清", "http://logo.test/logos/").endsWith("/CCTV4K.png"));
        assertNull(LogoResolver.telecomLogoUrl("CCTV8K超高清", "http://logo.test/logos/"));
    }
    @Test public void satelliteAndOthers() {
        assertTrue(LogoResolver.telecomLogoUrl("湖南卫视4K", "http://logo.test/logos/").contains("%E6%B9%96"));
        assertTrue(LogoResolver.telecomLogoUrl("CGTN法语", "http://logo.test/logos/").endsWith("/CGTN.png"));
        assertTrue(LogoResolver.telecomLogoUrl("CETV2", "http://logo.test/logos/").endsWith("/CETV2.png"));
        assertNull(LogoResolver.telecomLogoUrl("电影频道云影院 · 直播", "http://logo.test/logos/"));
        assertNull(LogoResolver.telecomLogoUrl(null, "http://logo.test/logos/"));
        assertEquals(null, LogoResolver.telecomLogoUrl("", "http://logo.test/logos/"));
    }
}
