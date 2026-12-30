/*
 * Copyright (c) 2026 Mozilla Foundation
 *
 * Permission is hereby granted, free of charge, to any person obtaining a
 * copy of this software and associated documentation files (the "Software"),
 * to deal in the Software without restriction, including without limitation
 * the rights to use, copy, modify, merge, publish, distribute, sublicense,
 * and/or sell copies of the Software, and to permit persons to whom the
 * Software is furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL
 * THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
 * FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER
 * DEALINGS IN THE SOFTWARE.
 */

package nu.validator.xml;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import org.eclipse.jetty.util.Promise;
import org.eclipse.jetty.util.SocketAddressResolver;

/**
 * Resolves host names for the HTTP client, and gives it only addresses on the public internet to connect to. The client
 * asks for the address of every host it opens a connection to, so this applies to the target of a redirect too, and
 * to whatever address a DNS name has at that moment.
 */
class PublicAddressResolver implements SocketAddressResolver {

    static class ForbiddenAddressException extends IOException {
        ForbiddenAddressException(String message) {
            super(message);
        }
    }

    private final SocketAddressResolver resolver;

    private final BooleanSupplier allowAnyAddress;

    PublicAddressResolver(SocketAddressResolver resolver,
            BooleanSupplier allowAnyAddress) {
        this.resolver = resolver;
        this.allowAnyAddress = allowAnyAddress;
    }

    @Override
    public void resolve(String host, int port,
            Promise<List<InetSocketAddress>> promise) {
        if (!isAllowedPort(port)) {
            promise.failed(new ForbiddenAddressException("Forbidden port"));
            return;
        }
        if (allowAnyAddress.getAsBoolean()) {
            resolver.resolve(host, port, promise);
            return;
        }
        resolver.resolve(host, port,
                new Promise<List<InetSocketAddress>>() {
                    @Override
                    public void succeeded(List<InetSocketAddress> addresses) {
                        List<InetSocketAddress> allowed = new ArrayList<>();
                        for (InetSocketAddress address : addresses) {
                            if (isAllowed(address)) {
                                allowed.add(address);
                            }
                        }
                        if (allowed.isEmpty()) {
                            promise.failed(new ForbiddenAddressException(
                                    "Forbidden host"));
                        } else {
                            promise.succeeded(allowed);
                        }
                    }

                    @Override
                    public void failed(Throwable failure) {
                        promise.failed(failure);
                    }
                });
    }

    static boolean isAllowedPort(int port) {
        return port == 80 || port == 81 || port == 443 || port >= 1024;
    }

    private static boolean isAllowed(InetSocketAddress socketAddress) {
        InetAddress address = socketAddress.getAddress();
        if (address == null || !isPublic(address)) {
            return false;
        }
        int port = socketAddress.getPort();
        // A firewall doesn't apply to a connection the machine makes to its own public address.
        return port == 80 || port == 443 || !isOwnAddress(address);
    }

    private static boolean isOwnAddress(InetAddress address) {
        try {
            return NetworkInterface.getByInetAddress(address) != null;
        } catch (SocketException e) {
            return true;
        }
    }

    /**
     * Checks whether an address is on the public internet, going by the IANA special-purpose address registries.
     */
    static boolean isPublic(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address) {
            return isPublicIPv4(bytes, 0);
        }
        // 64:ff9b::/96 (NAT64): The last four bytes are an IPv4 address.
        if (startsWith(bytes, 0x00, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0)) {
            return isPublicIPv4(bytes, 12);
        }
        // 2002::/16 (6to4): An IPv4 address follows the prefix.
        if (startsWith(bytes, 0x20, 0x02)) {
            return isPublicIPv4(bytes, 2);
        }
        // 2001::/23 is for special purposes, such as Teredo. 2001:db8::/32 and 3fff::/20 are for documentation.
        if ((startsWith(bytes, 0x20, 0x01) && (bytes[2] & 0xfe) == 0)
                || startsWith(bytes, 0x20, 0x01, 0x0d, 0xb8)
                || (startsWith(bytes, 0x3f, 0xff) && (bytes[2] & 0xf0) == 0)) {
            return false;
        }
        // 2000::/3 is the only range assigned for global unicast.
        return (bytes[0] & 0xe0) == 0x20;
    }

    private static boolean isPublicIPv4(byte[] bytes, int offset) {
        int a = bytes[offset] & 0xff;
        int b = bytes[offset + 1] & 0xff;
        int c = bytes[offset + 2] & 0xff;
        int d = bytes[offset + 3] & 0xff;
        return !(a == 0 || a == 10 || a == 127 || a >= 224
                || (a == 100 && (b & 0xc0) == 64)
                || (a == 169 && b == 254)
                // The Azure platform endpoint, which only Azure's virtual machines can reach
                || (a == 168 && b == 63 && c == 129 && d == 16)
                || (a == 172 && (b & 0xf0) == 16)
                || (a == 192 && b == 0 && c == 0)
                // Documentation
                || (a == 192 && b == 0 && c == 2)
                || (a == 198 && b == 51 && c == 100)
                || (a == 203 && b == 0 && c == 113)
                || (a == 192 && b == 168)
                || (a == 198 && (b & 0xfe) == 18));
    }

    private static boolean startsWith(byte[] bytes, int... prefix) {
        for (int i = 0; i < prefix.length; i++) {
            if ((bytes[i] & 0xff) != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
