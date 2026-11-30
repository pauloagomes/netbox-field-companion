package br.com.fieldcompanion.buildlogic;

import java.util.regex.Pattern;

public record BuildVersion(String name, int code) {
    private static final Pattern VERSION = Pattern.compile(
            "(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)");

    public static BuildVersion parse(String name) {
        var match = VERSION.matcher(name == null ? "" : name);
        if (!match.matches()) {
            throw new IllegalArgumentException(
                    "Defina VERSION_NAME em version.properties no formato MAJOR.MINOR.PATCH, sem zeros à esquerda.");
        }
        var minor = match.group(2);
        var patch = match.group(3);
        if (minor.length() > 2 || patch.length() > 2) {
            throw new IllegalArgumentException("MINOR e PATCH devem estar entre 0 e 99.");
        }
        var major = match.group(1);
        if (major.length() > 6) {
            throw new IllegalArgumentException("O versionCode excede o limite de um inteiro do Android.");
        }
        var code = Long.parseLong(major) * 10_000 + Integer.parseInt(minor) * 100 + Integer.parseInt(patch);
        if (code == 0 || code > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("O versionCode do Android deve estar entre 1 e " + Integer.MAX_VALUE + ".");
        }
        return new BuildVersion(name, (int) code);
    }
}
