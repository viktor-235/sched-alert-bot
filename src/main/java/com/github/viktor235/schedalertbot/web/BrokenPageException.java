package com.github.viktor235.schedalertbot.web;

/**
 * The page loaded, but its content does not look like valid data: no items and no empty-list marker,
 * a blank required value, or a value that cannot be parsed. The message says what is wrong and where,
 * so a stack trace adds nothing.
 */
public class BrokenPageException extends ScraperException {

    public BrokenPageException(String message) {
        super(message);
    }

    public BrokenPageException(String message, Throwable cause) {
        super(message, cause);
    }
}
