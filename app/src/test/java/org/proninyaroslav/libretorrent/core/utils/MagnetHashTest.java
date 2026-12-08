/*
 * This file is part of SiteTorrent, a fork of LibreTorrent.
 *
 * SiteTorrent is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.core.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/*
 * BitTorrent v2 (BEP 52) input handling on the app side. Parsing the magnet
 * itself is done by native libtorrent (2.0: v1, v2 and hybrid), which cannot
 * load in a JVM test; the emulator smoke test covers it (step i).
 * Synthetic hashes only.
 */
public class MagnetHashTest {
    private static final String V1 = "0123456789abcdef0123456789abcdef01234567";
    private static final String V2 =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Test
    public void v1HashIsAccepted() {
        assertTrue(Utils.isHash(V1));
        assertEquals("magnet:?xt=urn:btih:" + V1, Utils.normalizeMagnetHash(V1));
    }

    @Test
    public void v2HashIsAccepted() {
        assertTrue(Utils.isHash(V2));
        assertTrue(Utils.isHash(V2.toUpperCase()));
        assertEquals("magnet:?xt=urn:btmh:1220" + V2, Utils.normalizeMagnetHash(V2));
        assertEquals("magnet:?xt=urn:btmh:1220" + V2, Utils.normalizeMagnetHash(" " + V2 + " "));
    }

    @Test
    public void otherLengthsAreRejected() {
        assertFalse(Utils.isHash(V2.substring(0, 50)));
        assertFalse(Utils.isHash(V2 + "0"));
        assertFalse(Utils.isHash("xyz"));
        assertFalse(Utils.isHash(""));
    }
}
