package com.faultlens.api.workspace;

import com.faultlens.common.exception.ConflictException;
import lombok.Getter;

/** The slug belongs to another workspace or project; carries the next free one for the client to offer. */
@Getter
public class SlugTakenException extends ConflictException {
    private final String suggestion;

    public SlugTakenException(String slug, String suggestion) {
        super("\"" + slug + "\" is already taken", "SLUG_TAKEN");
        this.suggestion = suggestion;
    }
}
