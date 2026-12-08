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

package org.proninyaroslav.libretorrent.core.model.session;

import android.content.Context;
import android.system.Os;

import androidx.annotation.NonNull;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Enumeration;

final class SslCertificateStore {
    private static final String CA_BUNDLE_FILE = "trusted-ca.pem";

    private SslCertificateStore() {
    }

    /* libtorrent4j 2.1.0-39 has no CA path setting; its OpenSSL build honors SSL_CERT_FILE. */
    static File install(@NonNull Context appContext) throws GeneralSecurityException, IOException {
        KeyStore keyStore = KeyStore.getInstance("AndroidCAStore");
        keyStore.load(null);

        File bundle = new File(appContext.getFilesDir(), CA_BUNDLE_FILE);
        File temporary = new File(appContext.getFilesDir(), CA_BUNDLE_FILE + ".tmp");
        int certificateCount = 0;
        try {
            try (Writer writer = new OutputStreamWriter(
                    new FileOutputStream(temporary, false), StandardCharsets.US_ASCII)) {
                Enumeration<String> aliases = keyStore.aliases();
                Base64.Encoder encoder = Base64.getMimeEncoder(64, new byte[]{'\n'});
                while (aliases.hasMoreElements()) {
                    Certificate certificate = keyStore.getCertificate(aliases.nextElement());
                    if (!(certificate instanceof X509Certificate)) {
                        continue;
                    }
                    writer.write("-----BEGIN CERTIFICATE-----\n");
                    writer.write(encoder.encodeToString(certificate.getEncoded()));
                    writer.write("\n-----END CERTIFICATE-----\n");
                    certificateCount++;
                }
            }
            if (certificateCount == 0) {
                throw new CertificateException("Android trust store contains no certificates");
            }
            Files.move(temporary.toPath(), bundle.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            if (temporary.exists() && !temporary.delete()) {
                temporary.deleteOnExit();
            }
        }

        try {
            Os.setenv("SSL_CERT_FILE", bundle.getAbsolutePath(), true);
        } catch (android.system.ErrnoException e) {
            throw new IOException("Unable to set OpenSSL CA bundle", e);
        }
        return bundle;
    }
}
