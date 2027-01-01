package com.rita.pdftool;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Plain text cues only. Neither HTML nor ASS drawing commands are executed. */
final class SubtitleTrack {
    private static final Pattern CLOCK = Pattern.compile("(?:(\\d{1,3}):)?(\\d{1,2}):(\\d{2})[.,](\\d{1,3})");
    private static final Pattern TAGS = Pattern.compile("<[^<>\\n]{1,128}>|\\{\\\\[^{}\\n]{1,512}\\}");
    private static final class Cue {
        long start, end, latest;
        String text;
    }
    private final List<Cue> cues = new ArrayList<>();

    static int match(String video, String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (!(lower.endsWith(".srt") || lower.endsWith(".vtt") || lower.endsWith(".ass"))) return 0;
        String base = video.substring(0,video.lastIndexOf('.') > 0 ? video.lastIndexOf('.') : video.length())
                .toLowerCase(Locale.ROOT);
        String stem = lower.substring(0,lower.length()-4);
        if (base.isEmpty()) return 0;
        return stem.equals(base) ? 2 : stem.startsWith(base+".") ? 1 : 0;
    }

    private static long time(String value) {
        Matcher m=CLOCK.matcher(value.trim());
        if (!m.matches()) return -1;
        long h=m.group(1)==null ? 0 : Integer.parseInt(m.group(1));
        int min=Integer.parseInt(m.group(2)), sec=Integer.parseInt(m.group(3));
        if (min>=60 || sec>=60) return -1;
        return (h*3600+min*60+sec)*1000 + Integer.parseInt((m.group(4)+"00").substring(0,3));
    }

    private void add(String from,String to,String value) {
        if (value.isEmpty() || value.length()>4096 || value.contains("{\\p1}")) return;
        Cue cue=new Cue();
        cue.start=time(from);
        cue.end=time(to);
        if (cue.start<0 || cue.end<=cue.start) return;
        cue.text=TAGS.matcher(value).replaceAll("").replace("\\N","\n").replace("\\n","\n")
                .replace("\\h"," ").replace("&lt;","<").replace("&gt;",">").replace("&amp;","&").trim();
        if (!cue.text.isEmpty()) cues.add(cue);
    }

    static SubtitleTrack parse(String input) {
        SubtitleTrack result=new SubtitleTrack();
        String[] lines=input.replace("\uFEFF","").replace("\r\n","\n").replace('\r','\n').split("\n");
        for (int i=0; i<lines.length && result.cues.size()<50000; i++) {
            if (lines[i].length()>8192) continue;
            String line=lines[i].trim();
            if (line.regionMatches(true,0,"Dialogue:",0,9)) {
                String[] fields=line.substring(9).split(",",10);
                if (fields.length==10) result.add(fields[1],fields[2],fields[9]);
                continue;
            }
            int split=line.indexOf("-->");
            if (split<0) continue;
            String end=line.substring(split+3).trim().split("\\s+",2)[0];
            StringBuilder text=new StringBuilder();
            while (i+1<lines.length && !lines[i+1].trim().isEmpty() && !lines[i+1].contains("-->")) {
                String next=lines[++i];
                if (text.length()<4096) text.append(next).append('\n');
            }
            result.add(line.substring(0,split),end,text.toString());
        }
        result.cues.sort(Comparator.comparingLong(c -> c.start));
        long max=0;
        for (Cue c:result.cues) c.latest=max=Math.max(max,c.end);
        return result;
    }
    int size() { return cues.size(); }
    String at(long position) {
        int low=0,high=cues.size();
        while (low<high) {
            int mid=(low+high)>>>1;
            if (cues.get(mid).start<=position) low=mid+1;
            else high=mid;
        }
        String text="";
        for (int i=low-1;i>=0 && i>=low-128 && cues.get(i).latest>position;i--) {
            Cue cue=cues.get(i);
            if (cue.end<=position) continue;
            text=text.isEmpty() ? cue.text : cue.text+"\n"+text;
            if (text.length()>1000) break;
        }
        return text;
    }
}
