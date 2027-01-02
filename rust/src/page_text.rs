//! Read the PDF text layer, leaving raster images and path outlines untouched.
use hayro::hayro_interpret::{
    font::GlyphRun, hayro_cmap::BfString, interpret_page, BlendMode, ClipPath, Context, Device,
    DrawMode, DrawProps, Image, ImageDrawProps, InterpreterCache, InterpreterSettings, SoftMask,
    TransformExt,
};
use hayro::hayro_syntax::Pdf;
use hayro::kurbo::{BezPath, Rect};

#[derive(Default)]
struct Text {
    value: String,
    previous: Option<(f64, f64)>,
}

impl<'a> Device<'a> for Text {
    fn draw_path(&mut self, _: &BezPath, _: DrawProps<'a>, _: &DrawMode) {}
    fn push_clip_path(&mut self, _: &ClipPath) {}
    fn push_transparency_group(&mut self, _: f32, _: Option<SoftMask<'a>>, _: BlendMode) {}
    fn draw_image(&mut self, _: Image<'a, '_>, _: ImageDrawProps<'a>) {}
    fn pop_clip(&mut self) {}
    fn pop_transparency_group(&mut self) {}
    fn draw_glyph_run(&mut self, run: &GlyphRun<'_, 'a>, props: DrawProps<'a>, _: &DrawMode) {
        for glyph in run.glyphs() {
            if self.value.len() >= 1024 * 1024 {
                break;
            }
            let Some(code) = glyph.as_unicode() else {
                continue;
            };
            let t = (props.transform * glyph.transform()).as_coeffs();
            let (x, y) = (t[4], t[5]);
            if let Some((px, py)) = self.previous {
                if (y - py).abs() > 4.0 && (x < px || (y - py).abs() > 12.0) {
                    self.value.push('\n');
                }
            }
            self.previous = Some((x, y));
            match code {
                BfString::Char(ch) => self.value.push(ch),
                BfString::String(s) => self.value.push_str(&s),
            }
        }
    }
}

pub fn extract(pdf: &Pdf, index: usize) -> Option<String> {
    let page = pdf.pages().get(index)?;
    let (w, h) = page.render_dimensions();
    let cache = InterpreterCache::new();
    let mut ctx = Context::new(
        page.initial_transform(true).to_kurbo(),
        Rect::new(0., 0., w as f64, h as f64),
        &cache,
        page.xref(),
        InterpreterSettings::default(),
    );
    let mut text = Text::default();
    interpret_page(page, &mut ctx, &mut text);
    Some(text.value)
}
