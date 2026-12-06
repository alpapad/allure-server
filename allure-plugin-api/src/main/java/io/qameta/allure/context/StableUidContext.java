/*
 *  Copyright 2016-2026 Qameta Software Inc
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
// Modified by allure-server
package io.qameta.allure.context;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * This context makes an uid from a key. The uid is the first 8 bytes of the SHA-256 hash of the
 * key, as 16 lower-case hex characters. The same key always gives the same uid.
 * A null key gives a random uid.
 */
public class StableUidContext extends RandomUidContext {

    private static final String ALGORITHM = "SHA-256";

    private static final int UID_HASH_BYTES_COUNT = 8;

    private static final int HIGH_NIBBLE_SHIFT = 4;

    private static final int NIBBLE_MASK = 0x0f;

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    @Override
    public String uid(final String key) {
        if (key == null) {
            return super.uid(null);
        }
        final byte[] digest = digest(key);
        final char[] chars = new char[UID_HASH_BYTES_COUNT * 2];
        for (int i = 0; i < UID_HASH_BYTES_COUNT; i++) {
            chars[i * 2] = HEX[(digest[i] >> HIGH_NIBBLE_SHIFT) & NIBBLE_MASK];
            chars[i * 2 + 1] = HEX[digest[i] & NIBBLE_MASK];
        }
        return new String(chars);
    }

    @Override
    public boolean isStable() {
        return true;
    }

    private static byte[] digest(final String key) {
        try {
            // A MessageDigest is not thread-safe, so each call makes its own.
            return MessageDigest.getInstance(ALGORITHM).digest(key.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(ALGORITHM + " is not available", e);
        }
    }
}
