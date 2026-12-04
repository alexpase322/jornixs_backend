package com.apv.chronotrack.platform;

import jakarta.servlet.http.HttpServletRequest;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The address a request came from, to be shown only: nothing is decided with it. Anyone can send an
 * X-Forwarded-For header, and each proxy adds the address it saw at the end, so only the end can be
 * trusted. The last two public addresses are kept: the visitor and, if there is one, the outer proxy.
 */
final class ClientIp {

    private static final int HEADER_LENGTH = 2_000;
    private static final int ADDRESSES = 2;
    private static final Pattern IPV4 = Pattern.compile("((25[0-5]|2[0-4]\\d|1?\\d?\\d)(\\.(?!$)|$)){4}");
    private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:][0-9a-fA-F:.]{1,44}");

    private ClientIp() {
    }

    static String of(HttpServletRequest request) {
        List<String> addresses = new ArrayList<>();
        Enumeration<String> headers = request.getHeaders("X-Forwarded-For");
        while (headers != null && headers.hasMoreElements()) {
            String header = headers.nextElement();
            // The end is the part that matters
            for (String part : header.substring(Math.max(0, header.length() - HEADER_LENGTH)).split(",")) {
                addPublic(addresses, part.trim());
            }
        }
        addPublic(addresses, request.getRemoteAddr());
        if (addresses.isEmpty()) {
            return isAddress(request.getRemoteAddr()) ? request.getRemoteAddr() : null;
        }
        return String.join(", ", addresses.subList(Math.max(0, addresses.size() - ADDRESSES), addresses.size()));
    }

    private static void addPublic(List<String> addresses, String text) {
        if (isAddress(text) && !isPrivate(text)) {
            addresses.add(text);
        }
    }

    private static boolean isAddress(String text) {
        return text != null && (IPV4.matcher(text).matches()
                || (text.indexOf(':') >= 0 && IPV6.matcher(text).matches() && parse(text) != null));
    }

    private static boolean isPrivate(String text) {
        InetAddress address = parse(text);
        return address == null || address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || (address.getAddress().length == 16 && (address.getAddress()[0] & 0xfe) == 0xfc);
    }

    /** Never asks a name server: only numeric addresses get here. */
    private static InetAddress parse(String text) {
        try {
            return InetAddress.getByName(text);
        } catch (UnknownHostException e) {
            return null;
        }
    }
}
