package com.docharbor.config;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ClientAddressResolver {
    public static final String ATTRIBUTE = ClientAddressResolver.class.getName() + ".address";
    public record Address(String clientIp, String peerIp) {}
    private final List<Network> trustedProxies;

    public ClientAddressResolver(@Value("${TRUSTED_PROXY_CIDRS:}") String trustedProxyCidrs) {
        List<Network> networks = new ArrayList<>();
        if (trustedProxyCidrs != null && !trustedProxyCidrs.isBlank()) {
            for (String value : trustedProxyCidrs.split(",", -1)) networks.add(network(value.trim()));
        }
        trustedProxies = List.copyOf(networks);
    }

    public Address resolve(HttpServletRequest request) {
        InetAddress peer = literal(request.getRemoteAddr());
        String peerIp = peer == null ? null : peer.getHostAddress();
        if (peer == null || trustedProxies.stream().noneMatch(network -> network.contains(peer.getAddress()))) {
            return new Address(peerIp, peerIp);
        }
        var rawHeaders = request.getHeaders("X-Real-IP");
        List<String> headers = rawHeaders == null ? List.of() : Collections.list(rawHeaders);
        InetAddress client = headers.size() == 1 ? literal(headers.getFirst()) : null;
        return new Address(client == null ? peerIp : client.getHostAddress(), peerIp);
    }

    private static Network network(String value) {
        String[] parts = value.split("/", -1);
        InetAddress address = parts.length < 1 ? null : literal(parts[0]);
        if (parts.length > 2 || address == null) throw invalidConfiguration();
        int width = address.getAddress().length * 8;
        int prefix = width;
        if (parts.length == 2) {
            if (!parts[1].matches("[0-9]{1,3}")) throw invalidConfiguration();
            prefix = Integer.parseInt(parts[1]);
            // InetAddress normalizes IPv4-mapped IPv6 to four bytes.
            if (parts[0].contains(":") && width == 32) prefix -= 96;
            if (prefix < 0 || prefix > width) throw invalidConfiguration();
        }
        return new Network(address.getAddress(), prefix);
    }

    private static IllegalArgumentException invalidConfiguration() {
        return new IllegalArgumentException("TRUSTED_PROXY_CIDRS 必須為數字 IP 或有效 IPv4／IPv6 CIDR，不能使用主機名稱或萬用字元。");
    }

    private static InetAddress literal(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 45 || !raw.equals(raw.trim())) return null;
        if (raw.contains(":")) {
            if (!raw.matches("[0-9a-fA-F:.]+")) return null;
        } else {
            String[] octets = raw.split("\\.", -1);
            if (octets.length != 4) return null;
            for (String octet : octets) {
                if (!octet.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(octet) > 255) return null;
            }
        }
        try {
            // Input is numeric-only; this call cannot perform a hostname lookup.
            return InetAddress.getByName(raw);
        } catch (UnknownHostException invalid) {
            return null;
        }
    }

    private record Network(byte[] address, int prefix) {
        private boolean contains(byte[] candidate) {
            if (candidate.length != address.length) return false;
            int complete = prefix / 8, remaining = prefix % 8;
            for (int index = 0; index < complete; index++) if (address[index] != candidate[index]) return false;
            if (remaining == 0) return true;
            int mask = 0xff << (8 - remaining);
            return (address[complete] & mask) == (candidate[complete] & mask);
        }
    }
}
