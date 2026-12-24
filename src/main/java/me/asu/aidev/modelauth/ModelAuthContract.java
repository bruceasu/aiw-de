package me.asu.aidev.modelauth;

/** Shared model identifier validation. */
public final class ModelAuthContract {
    private ModelAuthContract() {}
    public static boolean modelName(String value) {
        return value != null && value.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,159}");
    }
}
