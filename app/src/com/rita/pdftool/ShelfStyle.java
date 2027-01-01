package com.rita.pdftool;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.SectionIndexer;
import android.widget.TextView;

import java.io.File;
import java.util.function.IntConsumer;

/** Library display preferences are scoped to one type and one layout. */
final class ShelfStyle {
    private static SharedPreferences store(Context c) {
        return c.getSharedPreferences("shelf_layout", 0);
    }
    private static String key(int kind, boolean tiles) {
        return kind + (tiles ? ".grid." : ".list.");
    }
    private static final String[] RATIOS = {"原有比例", "方形 1∶1", "竖版 3∶4", "横版 16∶9"};
    static void settings(MainActivity host) {
        String[] labels = new String[8];
        for (int i=0; i<labels.length; i++) labels[i] = LibraryInventory.TYPES[i/2] + (i%2==0 ? " · 列表" : " · 网格");
        AppDialogs.builder(host).setTitle("书架显示").setItems(labels, (d,i) -> edit(host,i/2,i%2==1))
                .setNegativeButton("取消",null).show();
    }
    private static void edit(MainActivity host, int kind, boolean grid) {
        SharedPreferences p = store(host);
        String prefix = key(kind,grid);
        int lines = p.getInt(prefix+"lines",2);
        int ratio = p.getInt(prefix+"ratio",0);
        String[] keys = {"extension","size","date","compact","fast"};
        boolean[] defaults = {kind!=2,true,false,false,true};
        String[] labels = {"显示扩展名","显示大小","显示修改日期","紧凑间距","快速滚动与首字定位"};
        java.util.List<String> choices = new java.util.ArrayList<>();
        for (int i=0;i<keys.length;i++)
            choices.add((p.getBoolean(prefix+keys[i],defaults[i]) ? "✓  " : "　 ") + labels[i]);
        choices.add("标题行数　" + lines + " 行");
        if (grid) choices.add("封面比例　" + RATIOS[ratio]);
        AppDialogs.builder(host).setTitle(LibraryInventory.TYPES[kind]+(grid ? " · 网格" : " · 列表"))
                .setItems(choices.toArray(new String[0]), (d,i) -> {
                    if (i<keys.length) {
                        p.edit().putBoolean(prefix+keys[i],!p.getBoolean(prefix+keys[i],defaults[i])).apply();
                        edit(host,kind,grid);
                        return;
                    }
                    boolean title = i==keys.length;
                    AppDialogs.builder(host).setTitle(title ? "标题行数" : "封面宽高比")
                            .setSingleChoiceItems(title ? new String[]{"1 行","2 行","3 行"} : RATIOS,
                                    title ? lines-1 : ratio, (dialog,index) -> {
                                        p.edit().putInt(prefix+(title ? "lines" : "ratio"), title ? index+1 : index).apply();
                                        dialog.dismiss();
                                        edit(host,kind,grid);
                                    }).setNegativeButton("返回",(x,y) -> edit(host,kind,grid)).show();
                }).setPositiveButton("完成",(d,i) -> host.recreate())
                .setNeutralButton("恢复默认",(d,i) -> {
                    SharedPreferences.Editor editor = p.edit();
                    for (String k : p.getAll().keySet()) if (k.startsWith(prefix)) editor.remove(k);
                    editor.apply();
                    if (kind == 1 && grid) {
                        Prefs.setComicCols(true,2);
                        Prefs.setComicCols(false,3);
                    }
                    edit(host,kind,grid);
                }).setOnCancelListener(d -> host.recreate()).show();
    }

    static void setup(AbsListView list, int kind, String page, IntConsumer comicCols) {
        Context c = list.getContext();
        SharedPreferences p = store(c);
        boolean tiles = list instanceof GridView;
        String prefix = key(kind, tiles);
        list.setFastScrollEnabled(p.getBoolean(prefix+"fast",true));
        if (!tiles) return;
        GridView grid = (GridView) list;
        String colKey = prefix+"cols."+page;
        if (comicCols == null && p.contains(colKey)) grid.setNumColumns(p.getInt(colKey,3));
        ScaleGestureDetector detector = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            float scale;
            @Override public boolean onScaleBegin(ScaleGestureDetector d) { scale=1f; return true; }
            @Override public boolean onScale(ScaleGestureDetector d) {
                scale *= d.getScaleFactor();
                if (scale > 0.78f && scale < 1.28f) return true;
                int old = grid.getNumColumns();
                int next = Math.max(2,Math.min(6, old + (scale < 1f ? 1 : -1)));
                scale = 1f;
                if (next != old) {
                    int pos = grid.getFirstVisiblePosition();
                    if (comicCols != null) comicCols.accept(next);
                    else p.edit().putInt(colKey,next).apply();
                    grid.setNumColumns(next);
                    grid.setSelection(Math.max(pos,0));
                    grid.announceForAccessibility("每行 " + next + " 列");
                }
                return true;
            }
        });
        detector.setQuickScaleEnabled(false);
        grid.setOnTouchListener(new View.OnTouchListener() {
            boolean multi;
            @Override public boolean onTouch(View v, MotionEvent e) {
                if (e.getActionMasked()==MotionEvent.ACTION_DOWN) multi=false;
                if (e.getPointerCount()>1 && !multi) {
                    multi=true;
                    grid.getParent().requestDisallowInterceptTouchEvent(true);
                    MotionEvent cancel=MotionEvent.obtain(e);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    grid.onTouchEvent(cancel);
                    cancel.recycle();
                }
                detector.onTouchEvent(e);
                return multi;
            }
        });
    }

    static void title(View row, TextView title, int kind, boolean tiles) {
        SharedPreferences p = store(row.getContext());
        String prefix = key(kind,tiles);
        title.setSingleLine(false);
        int lines=p.getInt(prefix+"lines",2);
        title.setMaxLines(lines);
        if (tiles) title.setMinLines(lines);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (p.getBoolean(prefix+"compact",false)) {
            int gap=Ui.dp(row.getContext(),3);
            row.setPadding(row.getPaddingLeft()/2, gap, row.getPaddingRight()/2, gap);
        }
    }

    static int height(Context c,int kind,int width,int fallback) {
        switch (store(c).getInt(key(kind,true)+"ratio",0)) {
            case 1: return width;
            case 2: return width*4/3;
            case 3: return width*9/16;
            default: return fallback;
        }
    }
    static void cover(View cover, int kind) {
        cover.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            if (r<=l || r-l == or-ol) return;
            int h = height(v.getContext(), kind, r-l, kind==0 ? (r-l)*4/3 : b-t);
            if (h <= 0 || h==b-t) return;
            v.post(() -> {
                if (v.getWidth()!=r-l || v.getLayoutParams().height==h) return;
                v.getLayoutParams().height=h;
                v.requestLayout();
            });
        });
    }

    static String name(Context c, int kind, boolean tiles, String raw) {
        if (raw == null) return "";
        int dot=raw.lastIndexOf('.');
        return dot>0 && !store(c).getBoolean(key(kind,tiles)+"extension", kind!=2) ? raw.substring(0,dot) : raw;
    }
    static void detail(TextView label,int kind,boolean tiles,File file) {
        FileStatCache.Stat stat = FileStatCache.of(file);
        if (stat.isFile) detail(label,kind,tiles,stat.length,stat.lastModified);
    }
    static void detail(TextView label,int kind,boolean tiles,long size,long date) {
        SharedPreferences p = store(label.getContext());
        String prefix = key(kind,tiles);
        String value = label.getVisibility() == View.VISIBLE ? label.getText().toString() : "";
        if (size>=0 && !p.getBoolean(prefix+"size",true)) {
            String token=Util.size(size);
            if (value.equals(token)) value="";
            else if (value.startsWith(token+" · ")) value=value.substring(token.length()+3);
        }
        if (date>0 && p.getBoolean(prefix+"date",false))
            value=android.text.format.DateFormat.format("yyyy-MM-dd",date)+(value.isEmpty() ? "" : " · "+value);
        label.setText(value);
        label.setVisibility(value.isEmpty() ? View.INVISIBLE : View.VISIBLE);
    }

    static abstract class Rows extends BaseAdapter implements SectionIndexer {
        private ShelfSections index;
        String label(int i) {
            Object value=getItem(i);
            if (value instanceof File) return ((File)value).getName();
            if (value instanceof PdfGrouping.Group) return ((PdfGrouping.Group)value).title;
            if (value instanceof PdfGrouping.Series) return ((PdfGrouping.Series)value).title();
            if (value instanceof HomeView.Item) return Util.displayName(((HomeView.Item)value).path);
            return "";
        }
        private ShelfSections sections() {
            if (index==null) {
                index = new ShelfSections();
                for (int i=0,n=getCount();i<n;i++) index.add(i,label(i));
            }
            return index;
        }
        @Override public void notifyDataSetChanged() { index=null; super.notifyDataSetChanged(); }
        @Override public Object[] getSections() { return sections().labels.toArray(); }
        @Override public int getPositionForSection(int s) { return sections().position(s); }
        @Override public int getSectionForPosition(int pos) { return sections().section(pos); }
    }
}
