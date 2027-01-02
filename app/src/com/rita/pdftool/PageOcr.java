package com.rita.pdftool;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;

import com.googlecode.tesseract.android.TessBaseAPI;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;

/** Explicit, single-page OCR. Only language data is unpacked to private storage. */
final class PageOcr {
    private PageOcr() { }

    static synchronized String recognize(Context app, String path, int index, int angle) throws IOException {
        checkCancelled();
        File root = new File(app.getFilesDir(), "ocr-4.1.0");
        File data = new File(root, "tessdata");
        if (!data.isDirectory() && !data.mkdirs()) throw new IOException();
        unpack(app,data,"chi_sim.traineddata",2469156);
        unpack(app,data,"eng.traineddata",4113088);
        checkCancelled();
        PdfEngine source = PdfEngine.open(path);
        if (source == null) throw new IOException();
        Bitmap page;
        try { page = PageTools.render(source,index,3000,4500000); }
        finally { source.close(); }
        try {
            checkCancelled();
            if (angle!=0) {
                Matrix matrix = new Matrix();
                matrix.setRotate(angle);
                Bitmap rotated = Bitmap.createBitmap(page,0,0,page.getWidth(),page.getHeight(),matrix,true);
                if (rotated!=page) page.recycle();
                page=rotated;
            }
            TessBaseAPI reader = new TessBaseAPI();
            try {
                if (!reader.init(root.getAbsolutePath(),"chi_sim+eng")) throw new IOException();
                checkCancelled();
                reader.setImage(page);
                return reader.getUTF8Text();
            } finally { reader.recycle(); }
        } finally { page.recycle(); }
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    private static void unpack(Context app,File data,String name,int bytes) throws IOException {
        File model = new File(data,name);
        if (model.isFile() && model.length()==bytes) return;
        File tmp = new File(data,name+".tmp");
        try {
            try (InputStream in=app.getAssets().open("tessdata/"+name);
                    FileOutputStream out=new FileOutputStream(tmp)) {
                byte[] block=new byte[32768];
                int n;
                while ((n=in.read(block))!=-1) {
                    checkCancelled();
                    out.write(block,0,n);
                }
            }
            if (tmp.length()!=bytes || !Util.moveAtomically(tmp,model)) throw new IOException();
        } finally { if (tmp.exists()) tmp.delete(); }
    }
}
