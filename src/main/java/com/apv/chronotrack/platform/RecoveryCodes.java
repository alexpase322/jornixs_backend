package com.apv.chronotrack.platform;

import com.apv.chronotrack.utils.ScanTokens;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

/** One-use codes for the day the phone with the authenticator app is lost. Only their hashes are kept. */
final class RecoveryCodes {

    static final int COUNT = 10;
    private static final int BYTES = 10; // 80 bits: 16 letters and digits
    private static final SecureRandom RANDOM = new SecureRandom();

    private RecoveryCodes() {
    }

    /** Like ABCD-EFGH-IJKL-MNOP. */
    static List<String> generate() {
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < COUNT; i++) {
            byte[] bytes = new byte[BYTES];
            RANDOM.nextBytes(bytes);
            codes.add(Totp.toBase32(bytes).replaceAll("(.{4})(?=.)", "$1-"));
        }
        return codes;
    }

    /** What is stored. */
    static String hashes(List<String> codes) {
        return codes.stream().map(RecoveryCodes::hash).collect(Collectors.joining("\n"));
    }

    static int left(String hashes) {
        return list(hashes).size();
    }

    /** What is stored once this code is used, or empty when it is not one of them. */
    static Optional<String> use(String hashes, String code) {
        List<String> left = new ArrayList<>(list(hashes));
        return left.remove(hash(code)) ? Optional.of(String.join("\n", left)) : Optional.empty();
    }

    private static List<String> list(String hashes) {
        return hashes == null || hashes.isBlank() ? List.of() : Arrays.asList(hashes.split("\n"));
    }

    private static String hash(String code) {
        return ScanTokens.sha256(code.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT));
    }
}
