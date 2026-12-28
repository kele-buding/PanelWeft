package org.panelweft.core;

import java.util.List;
import org.panelweft.api.*;

import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Immutable evidence for a single v1 snapshot. No substitution of another version is permitted. */
record ContentCheck(Ref exact, Kind kind, String json, String resource, Access previous, List<Link> panels) {
    static ContentCheck read(Ref ref) {
        var rows = sql().query("""
                SELECT a.kind,v.content,v.resource_id,v.content_access FROM asset_version v
                JOIN asset a ON a.id=v.asset_id WHERE v.id=? AND a.id=?
                """, row -> {
            var kind = Kind.valueOf(row.getString(1));
            return new ContentCheck(ref, kind, row.getString(2), row.getString(3), Access.valueOf(row.getString(4)),
                    kind == Kind.PAGE ? LinkRepository.links(ref, 0) : List.of());
        }, LinkRepository.id(ref), ref.asset().value().toString());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    Access access() {
        if (kind == Kind.NOVEL) return previous; // The chapter projection is verified at project admission.
        Content content;
        try {
            content = VersionContent.read(kind, exact, json, resource);
        } catch (IllegalStateException failure) {
            if (!VersionContent.localFailure(kind, json)) throw failure;
            return Access.CORRUPT;
        }
        if (content instanceof PageLayout page && !panels.equals(LinkRepository.panels(page))) {
            throw new IllegalStateException("Panel projection conflict");
        }
        return Access.AVAILABLE;
    }

    boolean update(Access observed) {
        return sql().update("""
                UPDATE asset_version SET content_access=?,content_round=content_round+?
                WHERE id=? AND asset_id=? AND content_access=? AND content=? AND resource_id IS ?
                """, observed.name(), GraphSnapshot.broken(observed) && !GraphSnapshot.broken(previous) ? 1 : 0,
                LinkRepository.id(exact), exact.asset().value().toString(), previous.name(), json, resource) == 1;
    }
}
