/*
 * Copyright (C) 2026 Yaroslav Pronin <proninyaroslav@mail.ru>
 *
 * This file is part of LibreTorrent.
 *
 * LibreTorrent is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LibreTorrent is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LibreTorrent.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.proninyaroslav.libretorrent.core.utils;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class TrackerUrlTest {
    @Test
    public void removesCredentialsQueryAndFragment() {
        assertEquals(
                "https://example.com:443/announce",
                Utils.sanitizeTrackerUrl(
                        "https://user:password@example.com:443/announce?passkey=secret#fragment"
                )
        );
    }

    @Test
    public void retainsEncodedPathAndPort() {
        assertEquals(
                "udp://example.com:6969/announce%20path",
                Utils.sanitizeTrackerUrl("udp://example.com:6969/announce%20path?key=secret")
        );
    }

    @Test
    public void malformedUrlStillDropsSensitiveParts() {
        assertEquals(
                "https://example host/announce",
                Utils.sanitizeTrackerUrl("https://user:secret@example host/announce?key=secret")
        );
        assertEquals("not a url", Utils.sanitizeTrackerUrl("not a url?key=secret"));
    }

    @Test
    public void leavesCleanUrlUnchanged() {
        assertEquals(
                "https://example.com/announce",
                Utils.sanitizeTrackerUrl("https://example.com/announce")
        );
        assertEquals("", Utils.sanitizeTrackerUrl(null));
    }
}
