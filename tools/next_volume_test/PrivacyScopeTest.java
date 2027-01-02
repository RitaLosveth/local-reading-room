package com.rita.pdftool;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class PrivacyScopeTest {
    private static int checks;
    private static void require(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
        checks++;
    }

    public static void main(String[] args) {
        File root = new File("storage/Secret").getAbsoluteFile();
        File book = new File(root, "nested/same.txt");
        File other = new File("storage/Secret2/same.txt").getAbsoluteFile();
        List<File> files = Arrays.asList(book, other);
        List<String> folders = Collections.singletonList(root.getPath());
        PrivacyScope locked = new PrivacyScope(folders, false, false);
        PrivacyScope open = new PrivacyScope(folders, true, false);
        LibrarySearch search = new LibrarySearch();
        require(!PrivacyScope.current.locked && !PrivacyScope.hidden(book.getPath()), "old install");
        require(search.find(files, 0, files, list -> {}, "same").size() == 2, "unfiltered");
        PrivacyScope.current = locked;
        require(PrivacyScope.hidden(root.getPath()), "folder itself");
        require(PrivacyScope.hidden(book.getPath()), "nested");
        require(PrivacyScope.hidden(book.getPath().toUpperCase(java.util.Locale.ROOT)), "storage case alias");
        require(!PrivacyScope.hidden(other.getPath()), "prefix sibling");
        require(!PrivacyScope.hidden(null) && !PrivacyScope.hidden(""), "unbound views");
        require(PrivacyScope.hideCover(book.getPath()) && !PrivacyScope.hideCover(other.getPath()), "cover");
        require(search.find(files, 0, files, list -> {}, "same").equals(Collections.singletonList(other)), "cached index");
        PrivacyScope.current = open;
        require(!PrivacyScope.hideCover(book.getPath()), "visible while open");
        require(search.find(files, 0, files, list -> {}, "same").size() == 2, "unlock restores both");
        PrivacyScope.current = new PrivacyScope(folders, true, true);
        require(PrivacyScope.hideCover(book.getPath()) && !PrivacyScope.hidden(book.getPath()), "optional cover");
        PrivacyScope.current = locked;
        require(search.find(files, 0, files, list -> {}, "").size() == 1 && files.size() == 2, "relock preserves data");
        require(!new PrivacyScope(Collections.emptyList(), true, true).unlocked, "no roots");

        PrivacyScope.Session s = new PrivacyScope.Session();
        require(!s.appVerified, "process starts locked");
        s.start();
        s.appVerified = true;
        s.start();
        require(!s.stop(100, false) && !s.expire(99000, 0) && s.appVerified, "switch reader");
        require(s.stop(100000, false), "last screen");
        require(!s.expire(114999, 15000) && s.appVerified, "before timeout");
        require(s.expire(115000, 15000) && !s.appVerified, "at timeout");
        s.start();
        s.stop(120000, true);
        require(!s.expire(120001, 0), "configuration");
        s.start();
        s.stop(130000, false);
        require(s.expire(130000, 0), "immediate");
        System.out.println("PrivacyScope: " + checks + " passed");
    }
}
