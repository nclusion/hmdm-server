package com.hmdm.rest.resource;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * <p>Tests for {@link UpdateResource#getFileNameFromUrl(String)}. A semicolon is a path-parameter
 * separator in URL routing, so it must never survive in the file name derived from a URL.</p>
 */
public class UpdateResourceFileNameTest {

    @Test
    public void semicolonIsReplacedWithUnderscore() {
        assertEquals("my_file.apk", UpdateResource.getFileNameFromUrl("https://host/files/cust/my;file.apk"));
    }

    @Test
    public void semicolonInOnlyLastSegmentIsReplaced() {
        assertEquals("my_file.apk", UpdateResource.getFileNameFromUrl("https://host/files/my;dir/my;file.apk"));
    }

    @Test
    public void plainNameIsUnchanged() {
        assertEquals("plain.apk", UpdateResource.getFileNameFromUrl("https://host/files/cust/plain.apk"));
    }

    @Test
    public void urlWithoutSlashReturnsWholeValue() {
        assertEquals("plain.apk", UpdateResource.getFileNameFromUrl("plain.apk"));
    }
}
