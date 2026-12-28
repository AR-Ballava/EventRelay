package com.eventrelay.common;

import java.net.URI;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

public record TargetPolicy(Set<String> urls) {
    public TargetPolicy(String configured) {
        this(Arrays.stream(configured.split(",")).map(String::trim).collect(Collectors.toUnmodifiableSet()));
    }

    public TargetPolicy {
        urls = Set.copyOf(urls);
        for (String url : urls) {
            URI uri = URI.create(url);
            boolean demo = url.matches("http://receiver:8080/(ok|retry|reject|load)");
            if ((!demo && !"https".equals(uri.getScheme())) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getFragment() != null || uri.getQuery() != null
                    || url.length() > 1024 || !url.equals(uri.toASCIIString())) {
                throw new IllegalArgumentException("Configure exact HTTPS targets without credentials or query strings");
            }
        }
    }

    public boolean allows(String url) {
        return url != null && urls.contains(url);
    }
}
