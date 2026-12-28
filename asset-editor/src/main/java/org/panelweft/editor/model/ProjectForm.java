package org.panelweft.editor.model;

import java.nio.file.Path;

/** The new-project form values captured when the user confirms creation. */
public record ProjectForm(String name, String description, Path directory, boolean autoOpen) {}
