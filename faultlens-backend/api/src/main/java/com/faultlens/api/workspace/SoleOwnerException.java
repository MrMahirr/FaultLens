package com.faultlens.api.workspace;

import com.faultlens.common.exception.ConflictException;
import java.util.List;
import lombok.Getter;

/** The account is the only owner of workspaces; names them so the administrator knows what to hand over. */
@Getter
public class SoleOwnerException extends ConflictException {
    private final List<String> workspaces;

    public SoleOwnerException(List<String> workspaces) {
        super("The user is the only owner of: " + String.join(", ", workspaces), "SOLE_OWNER");
        this.workspaces = List.copyOf(workspaces);
    }
}
