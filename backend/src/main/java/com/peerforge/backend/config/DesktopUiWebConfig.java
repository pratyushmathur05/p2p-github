package com.peerforge.backend.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;

@Configuration
@EnableConfigurationProperties(DesktopProperties.class)
@ConditionalOnProperty(name = "peerforge.desktop.ui-enabled", havingValue = "true")
public class DesktopUiWebConfig implements WebMvcConfigurer {

    private final DesktopProperties desktopProperties;

    public DesktopUiWebConfig(DesktopProperties desktopProperties) {
        this.desktopProperties = desktopProperties;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        Path uiDir = desktopProperties.resolveUiDirPath();
        String baseLocation = toDirectoryUri(uiDir);
        String assetsLocation = toDirectoryUri(uiDir.resolve("assets"));

        registry.addResourceHandler("/assets/**")
                .addResourceLocations(assetsLocation);

        registry.addResourceHandler(
                        "/peerforge-guide.pdf",
                        "/favicon.ico",
                        "/robots.txt",
                        "/manifest.webmanifest"
                )
                .addResourceLocations(baseLocation);
    }

    static String toDirectoryUri(Path dir) {
        String uri = dir.toUri().toString();
        return uri.endsWith("/") ? uri : uri + "/";
    }
}
