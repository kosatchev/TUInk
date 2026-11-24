package dev.tuink.storage.jvm;

import java.io.File;
import java.io.IOException;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.file.Path;
import java.util.LinkedHashSet;

/** Includes the service descriptor as well as classes in manually forked test JVMs. */
final class LinuxXattrTestRuntime {
    private static final String SERVICE = "META-INF/services/dev.tuink.storage.jvm.spi.LinuxXattrAccess";

    private LinuxXattrTestRuntime() {}

    /** The platform module packages its provider descriptor beside its classes; isolate them for failure probes. */
    static String classesOnly(Path fixture) throws Exception {
        Path source = Path.of(LinuxXattrProvider.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        if (java.nio.file.Files.isDirectory(source)) return source.toString();
        Path output = fixture.resolve("platform-classes.jar");
        try (var input = new java.util.jar.JarFile(source.toFile());
             var target = new java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(output))) {
            var entries = input.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (!entry.getName().endsWith(".class")) continue;
                target.putNextEntry(new java.util.jar.JarEntry(entry.getName()));
                try (var bytes = input.getInputStream(entry)) { bytes.transferTo(target); }
                target.closeEntry();
            }
        }
        return output.toString();
    }

    static String classpath() throws Exception {
        ClassLoader loader = LinuxXattrTestRuntime.class.getClassLoader();
        Class<?> provider = Class.forName("dev.tuink.storage.jvm.LinuxXattrProvider", false, loader);
        var entries = new LinkedHashSet<String>();
        entries.add(Path.of(provider.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        var resources = loader.getResources(SERVICE);
        boolean found = false;
        while (resources.hasMoreElements()) {
            URL resource = resources.nextElement();
            found = true;
            if (resource.getProtocol().equals("jar")) {
                entries.add(Path.of(((JarURLConnection) resource.openConnection()).getJarFileURL().toURI()).toString());
            } else if (resource.getProtocol().equals("file")) {
                Path root = Path.of(resource.toURI());
                for (int index = 0; index < 3; index++) root = root.getParent();
                entries.add(root.toString());
            } else {
                throw new IOException("Unsupported service resource URL: " + resource);
            }
        }
        if (!found) throw new IOException("The JVM storage provider's service descriptor is missing");
        return String.join(File.pathSeparator, entries);
    }
}
