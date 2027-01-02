#[path = "../src/page_text.rs"]
mod page_text;
use hayro::hayro_syntax::Pdf;

fn build_pdf(objects: &[String]) -> Pdf {
    let mut data = b"%PDF-1.7\n".to_vec();
    let mut offsets = vec![0usize];
    for (i, obj) in objects.iter().enumerate() {
        offsets.push(data.len());
        data.extend(format!("{} 0 obj\n{obj}\nendobj\n", i + 1).as_bytes());
    }
    let xref = data.len();
    data.extend(format!("xref\n0 {}\n0000000000 65535 f \n", offsets.len()).as_bytes());
    for offset in &offsets[1..] {
        data.extend(format!("{offset:010} 00000 n \n").as_bytes());
    }
    data.extend(
        format!(
            "trailer\n<< /Size {} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n",
            offsets.len()
        )
        .as_bytes(),
    );
    Pdf::new(data).expect("fixture pdf")
}

fn fixture(stream: &str) -> Pdf {
    build_pdf(&[
        "<< /Type /Catalog /Pages 2 0 R >>".into(),
        "<< /Type /Pages /Count 1 /Kids [3 0 R] >>".into(),
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 300] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>".into(),
        format!("<< /Length {} >>\nstream\n{}\nendstream",stream.len(),stream),
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>".into(),
    ])
}

#[test]
fn finds_text_and_respects_new_lines() {
    let pdf = fixture("BT /F1 14 Tf 20 180 Td (First line) Tj 0 -18 Td (Room 123) Tj ET");
    assert_eq!(page_text::extract(&pdf, 0).unwrap(), "First line\nRoom 123");
}

#[test]
fn empty_vector_page_and_out_of_bounds_are_distinct() {
    let pdf = fixture("10 10 50 40 re f");
    assert_eq!(page_text::extract(&pdf, 0).unwrap(), "");
    assert!(page_text::extract(&pdf, 1).is_none());
}
