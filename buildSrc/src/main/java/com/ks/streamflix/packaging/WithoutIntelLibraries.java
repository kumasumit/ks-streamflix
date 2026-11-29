package com.ks.streamflix.packaging;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.gradle.api.artifacts.transform.InputArtifact;
import org.gradle.api.artifacts.transform.TransformAction;
import org.gradle.api.artifacts.transform.TransformOutputs;
import org.gradle.api.artifacts.transform.TransformParameters;
import org.gradle.api.file.FileSystemLocation;
import org.gradle.api.provider.Provider;

/**
 * macOS builds are Apple silicon only (KS-Suite specs/release-cycle.md). Some libraries' jars carry
 * Intel code beside Apple silicon (skiko, sqlite-jdbc, netty's QUIC): this gives the jar without it.
 * Used by desktop/mac, which also checks the finished app with {@link #intelCodeIn(File)}.
 * In Java, in buildSrc: Gradle cannot register a transform declared in a build script here.
 */
public abstract class WithoutIntelLibraries implements TransformAction<TransformParameters.None> {
    @InputArtifact
    public abstract Provider<FileSystemLocation> getInput();

    @Override
    public void transform(TransformOutputs outputs) {
        File jar = getInput().get().getAsFile();
        try {
            Set<String> dropped = new HashSet<>();
            for (String name : intelCodeIn(jar)) {
                dropped.add(name);
                dropped.add(name + ".sha256");
            }
            if (dropped.isEmpty()) {
                outputs.file(getInput());
                return;
            }
            File out = outputs.file(jar.getName());
            try (ZipInputStream from = new ZipInputStream(new BufferedInputStream(new FileInputStream(jar)));
                 ZipOutputStream to = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out)))) {
                for (ZipEntry e = from.getNextEntry(); e != null; e = from.getNextEntry()) {
                    if (dropped.contains(e.getName())) continue;
                    ZipEntry copy = new ZipEntry(e.getName());
                    copy.setTime(e.getTime());
                    to.putNextEntry(copy);
                    from.transferTo(to);
                    to.closeEntry();
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The libraries inside a jar, or the file itself ("" then), that hold Intel code. */
    public static Set<String> intelCodeIn(File file) throws IOException {
        Set<String> found = new HashSet<>();
        if (file.getName().endsWith(".jar")) {
            try (ZipFile zip = new ZipFile(file)) {
                for (Enumeration<? extends ZipEntry> all = zip.entries(); all.hasMoreElements(); ) {
                    ZipEntry e = all.nextElement();
                    if (!e.getName().endsWith(".dylib") && !e.getName().endsWith(".jnilib")) continue;
                    try (InputStream in = zip.getInputStream(e)) {
                        if (isIntel(in.readNBytes(4096))) found.add(e.getName());
                    }
                }
            }
        } else {
            try (InputStream in = new FileInputStream(file)) {
                if (isIntel(in.readNBytes(4096))) found.add("");
            }
        }
        return found;
    }

    /** Whether the start of a file is a Mach-O library or program with x86_64 or i386 code. */
    static boolean isIntel(byte[] b) {
        if (b.length < 8) return false;
        long magic = number(b, 0, false);
        // A thin file: the architecture follows, in the file's own (little-endian) order.
        if (magic == 0xCFFAEDFEL || magic == 0xCEFAEDFEL) return intel(number(b, 4, true));
        // A universal file lists its architectures (a Java class starts the same way, with a larger number here).
        if (magic == 0xCAFEBABEL || magic == 0xCAFEBABFL) {
            long count = number(b, 4, false);
            int size = magic == 0xCAFEBABFL ? 32 : 20;
            for (int i = 0; count <= 20 && i < count && 12 + i * size <= b.length; i++) {
                if (intel(number(b, 8 + i * size, false))) return true;
            }
        }
        return false;
    }

    private static boolean intel(long cpu) {
        return cpu == 7L || cpu == 0x01000007L;
    }

    private static long number(byte[] b, int at, boolean little) {
        long v = 0;
        for (int i = 0; i < 4; i++) v = (v << 8) | (b[at + (little ? 3 - i : i)] & 255);
        return v;
    }
}
