package io.github.nabehhq.nabeh.properties;

/**
 * Configuration for semantic files.
 */
public class SemanticFiles {
    private String files = "classpath:nabeh/semantic.yaml";

    public String getFiles() {
        return files;
    }

    public void setFiles(String files) {
        this.files = files;
    }
}
