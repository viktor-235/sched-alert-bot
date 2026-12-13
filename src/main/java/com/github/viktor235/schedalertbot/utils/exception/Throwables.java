package com.github.viktor235.schedalertbot.utils.exception;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

public final class Throwables {

    private Throwables() {
    }

    /**
     * The error followed by its causes, outermost first. Stops at a cause already seen,
     * so a cyclic cause chain cannot loop forever.
     */
    public static List<Throwable> causeChain(Throwable e) {
        List<Throwable> chain = new ArrayList<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = e; cause != null && seen.add(cause); cause = cause.getCause()) {
            chain.add(cause);
        }
        return chain;
    }
}
