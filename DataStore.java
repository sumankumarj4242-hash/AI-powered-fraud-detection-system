package com.kavach;

import com.kavach.Model.State;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/** File-based persistence: the whole application state is saved in data/db.json. */
public class DataStore {
    private final Path file;

    public DataStore(Path file) { this.file = file; }

    /** Returns the saved state, or null when there is none. */
    public State load() {
        if (!Files.exists(file)) return null;
        try {
            State s = Json.convert(Json.parse(Files.readString(file, StandardCharsets.UTF_8)), State.class);
            if (s == null || s.config() == null || s.transactions() == null || s.versions() == null) {
                throw new IllegalArgumentException("missing fields");
            }
            return s;
        } catch (IOException | RuntimeException e) {
            // Keep the unreadable file (for example one written by the old PowerShell server).
            try {
                Path backup = file.resolveSibling("db.backup-" + System.currentTimeMillis() + ".json");
                Files.move(file, backup);
                System.err.println("Could not read saved data; moved it to " + backup);
            } catch (IOException io) {
                throw new IllegalStateException("Cannot read or back up " + file, io);
            }
            return null;
        }
    }

    public void save(State state) {
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temp, Json.write(state), StandardCharsets.UTF_8);
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new IllegalStateException("Could not save data", e);
        }
    }
}
