//! Html mails rendered to pixels with Blitz, without a web view: parsed, styled with Stylo, laid
//! out with Taffy and rasterised on the CPU with vello_cpu. What the app gets back are RGBA tiles
//! it puts into bitmaps, see `BlitzMailView` in the app.
//!
//! A mail is laid out once, as a [Mail], and then rendered in tiles of whatever part is shown, at
//! one scale for every place it is shown in: the app only scales the pixels, so a card and the page
//! that grows out of it show the very same picture, and nothing reflows on the way.
//!
//! Offline on purpose: a mail loads nothing, the only images are the `data:` urls the server
//! writes the embedded ones into. A remote image is left out, the way a mail client asks first.

use std::sync::Arc;

use anyrender::{PaintScene as _, render_to_buffer};
use anyrender_vello_cpu::VelloCpuImageRenderer;
use blitz_dom::{DocumentConfig, Node, NodeId, util::Color};
use blitz_html::HtmlDocument;
use blitz_paint::paint_scene;
use blitz_traits::net::{Bytes, NetHandler, NetProvider, Request};
use blitz_traits::shell::{ColorScheme, Viewport};
use data_url::DataUrl;
use markup5ever::{QualName, local_name, ns};
use peniko::Fill;
use peniko::kurbo::Rect;
use style::computed_values::visibility::T as Visibility;
use style::values::computed::Size;
use style::values::specified::box_::{DisplayInside, DisplayOutside};
use taffy::{CoreStyle as _, Overflow};

#[cfg(target_os = "android")]
mod jni;
#[cfg(target_os = "ios")]
mod ffi;
pub mod worker;

/// Answers `data:` urls with what they hold and everything else with nothing.
///
/// Every request is answered, right away: Blitz does not lay a document out while a stylesheet
/// linked in its head is outstanding, so one that is never answered -- a web font from Google, say
/// -- leaves the mail empty. Nothing is a stylesheet without rules, and an image or a font that
/// fails to decode, so a remote one is left out all the same.
struct DataUrlsOnly;

impl NetProvider for DataUrlsOnly {
    fn fetch(&self, _doc_id: usize, request: Request, handler: Box<dyn NetHandler>) {
        let bytes = (request.url.scheme() == "data")
            .then(|| DataUrl::process(request.url.as_str()).ok()?.decode_to_vec().ok())
            .flatten()
            .map(|(bytes, _)| bytes)
            .unwrap_or_default();
        handler.bytes(request.url.to_string(), Bytes::from(bytes));
    }
}

/// What the urls of a mail are resolved against. Without one, Blitz takes a `data:` url, which
/// nothing resolves against -- and panics at the first protocol-relative link (`//fonts.…`).
/// `.invalid` is reserved: it names no host, and nothing is fetched from it anyway.
const BASE_URL: &str = "https://mail.invalid/";

/// Where Blitz and a browser disagree on what mails are made of.
///
/// A height on a table row or cell is the least it is in a browser, and mails rely on that: a row
/// with a height of a line holds a whole newsletter. Blitz takes it as the height, so the rows run
/// into each other.
///
/// A cell given another display inline (`<td style="display: block">`, how templates centre their
/// content column) is wrapped in an anonymous cell by a browser and laid out as usual. Blitz drops
/// it from the row, and the whole mail with it, so it is made a cell again. Only the values that
/// show something are matched, so a cell hidden with `display: none` stays hidden.
///
/// A cell as wide as its table (`width: 100%`) holds its padding in a browser: no column grows
/// past the table. Blitz adds the padding on top in a fixed table with collapsed borders, so the
/// text runs out of the mail on the right; counted in, as a browser does.
///
/// Not a disagreement, but what every mail client does: a word too long for its line breaks, and so
/// do the lines of a `<pre>`. Either would otherwise zoom the mail out until nobody can read it.
const FIXES: &str = "<style>\
body { overflow-wrap: break-word; }\
pre { white-space: pre-wrap !important; }\
tr, td, th { height: auto !important; }\
:is(td, th):is([width='100%'], [style*='width:100%' i], [style*='width: 100%' i]) { box-sizing: border-box !important; }\
:is(td, th):is(\
[style*='display:block' i], [style*='display: block' i],\
[style*='display:inline' i], [style*='display: inline' i],\
[style*='display:flex' i], [style*='display: flex' i],\
[style*='display:grid' i], [style*='display: grid' i]\
) { display: table-cell !important; }\
</style>";

/// The width mails with a fixed layout are typically designed for, in css px.
const DESIGN_WIDTH: f32 = 640.0;

/// The margin a mail without one of its own gets, in css px of the screen: the app's, which the
/// header above the mail and a mail in plain text have as well.
const INSET: f32 = 24.0;

/// From where on the margin of a mail counts as one of its own, in css px of the screen. More than
/// the 8 px every html page has that says nothing about it.
const OWN_INSET: f32 = 10.0;

/// Text this small, in css px, is there to be hidden.
const UNSEEN_FONT_SIZE: f32 = 2.0;

/// How many characters a word has at least to be broken anywhere, see [break_long_words].
const LONG_WORD: usize = 30;

/// How many characters a mail has outside of its wide boxes at least to be more than them, see [zoom_out].
const OWN_TEXT: usize = 100;

/// How far a part of a mail is zoomed out at most, see [zoom_out].
const LEAST_ZOOM: f32 = 0.4;

/// Styles and lays [document] out until its size settles -- the images come in as messages, taken
/// up by the next pass -- and returns how wide and tall its content is, in css px. What overflows
/// counts: a float or a positioned box hangs out of the root's own box, and would be cut off; the
/// [padding] on the right is kept free of it.
fn settle(document: &mut HtmlDocument, padding: f32) -> (f32, f32) {
    let mut size = (f32::NAN, f32::NAN);
    for _ in 0..6 {
        document.resolve(0.0);
        let root = document.as_ref().root_element();
        let content = root.layout_children.borrow().iter().flatten()
            .map(|&id| right_edge(root.with(id), 0.0) + padding)
            .fold(0.0, f32::max);
        let settled = (root.scroll_width().max(right_edge(root, 0.0)).max(content), root.scroll_height());
        if settled == size {
            break;
        }
        size = settled;
    }
    size
}

/// The tables in [document] with nothing a table is made of in them, each with the `style` that
/// lays it out as a block instead, see [set_styles].
///
/// A browser wraps what stands in a table without a row and a cell around it -- a `<div>` that a
/// media query took from `display: table-cell` to `block`, text -- in an anonymous row and cell,
/// and lays it out as usual. Blitz leaves it out (`collect_table_cells`, "probably a table
/// caption"), and with it the whole mail: Unlayer's templates build every row as a
/// `<div style="display: table">` around such a column. A single anonymous cell stacks its content
/// like a block does, so a table that has no row, row group or cell at all becomes one. Found by
/// the computed styles: which display a child ends up with is up to the stylesheet.
fn tables_without_cells(document: &HtmlDocument) -> Vec<(NodeId, String)> {
    let display_of = |node: &Node| node.primary_styles().map(|style| style.clone_display());

    let doc = document.as_ref();
    let mut tables = Vec::new();
    let mut stack = vec![doc.root_element().id];
    while let Some(id) = stack.pop() {
        let Some(node) = doc.get_node(id) else { continue };
        stack.extend(node.children.iter().copied());

        let Some(display) = display_of(node) else { continue };
        if display.inside() != DisplayInside::Table {
            continue;
        }
        let has_parts = node.children.iter().filter_map(|&child| doc.get_node(child)).any(|child| {
            display_of(child).is_some_and(|display| {
                matches!(
                    display.inside(),
                    DisplayInside::TableRowGroup
                        | DisplayInside::TableHeaderGroup
                        | DisplayInside::TableFooterGroup
                        | DisplayInside::TableRow
                        | DisplayInside::TableCell
                        | DisplayInside::TableColumn
                        | DisplayInside::TableColumnGroup
                )
            })
        });
        if !has_parts {
            let block = if display.outside() == DisplayOutside::Inline { "inline-block" } else { "block" };
            tables.push((id, format!("display: {block} !important")));
        }
    }
    tables
}

/// The boxes in [document] with a fixed width of more than [width] css px, outermost first: the
/// 600 px table of a newsletter, or of one quoted in a reply.
fn boxes_wider_than(document: &HtmlDocument, width: f32) -> Vec<NodeId> {
    let doc = document.as_ref();
    let too_wide = |size: &Size| match size {
        Size::LengthPercentage(length) => length.0.to_length().is_some_and(|length| length.px() > width),
        _ => false,
    };
    let mut boxes = Vec::new();
    let mut level = vec![doc.root_element().id];
    while !level.is_empty() {
        let nodes: Vec<&Node> = level.iter().filter_map(|&id| doc.get_node(id)).collect();
        boxes.extend(nodes.iter().filter(|node| !is_image(node)).filter(|node| {
            node.primary_styles().is_some_and(|style| {
                let position = style.get_position();
                too_wide(&position.width) || too_wide(&position.min_width)
            })
        }).map(|node| node.id));
        level = nodes.iter().flat_map(|node| node.children.iter().copied()).collect();
    }
    boxes
}

/// Lets each of the [boxes] be as narrow as what is in it: a layout held open by its pictures
/// stays as wide as it is made.
fn shrink(document: &HtmlDocument, boxes: &[NodeId]) -> Vec<(NodeId, String)> {
    boxes.iter().filter_map(|&id| {
        let display = document.as_ref().get_node(id)?.primary_styles()?.clone_display();
        // A table without a width is only as wide as its content, a block fills its parent.
        let width = if display.inside() == DisplayInside::Table { "100%" } else { "auto" };
        Some((id, format!("width: {width} !important; min-width: 0 !important")))
    }).collect()
}

/// Zooms each of the [boxes] out, so that they take [overflow] css px less: a reply stays as large
/// as it is written, and only the newsletter it quotes gets smaller. Nothing when there is next to
/// no text outside of them -- then they are the mail -- or when they would end up unrecognisable.
fn zoom_out(document: &HtmlDocument, boxes: &[NodeId], overflow: f32) -> Vec<(NodeId, String)> {
    let doc = document.as_ref();
    let mut outermost = Vec::new();
    let mut text_outside = 0;
    let mut stack = vec![doc.root_element().id];
    while let Some(id) = stack.pop() {
        let Some(node) = doc.get_node(id) else { continue };
        if boxes.contains(&id) {
            outermost.push(node);
            continue;
        }
        // No box of its own: a stylesheet, the head, what is hidden.
        if node.primary_styles().is_some_and(|style| style.clone_display().outside() == DisplayOutside::None) {
            continue;
        }
        text_outside += node.text_data()
            .map_or(0, |text| text.content.split_whitespace().map(|word| word.chars().count()).sum());
        stack.extend(node.children.iter().copied());
    }
    if text_outside < OWN_TEXT {
        return Vec::new();
    }
    outermost.iter().filter_map(|node| {
        let width = node.final_layout().size.width;
        let zoom = (width - overflow) / width;
        (zoom >= LEAST_ZOOM).then(|| (node.id, format!("zoom: {zoom}")))
    }).collect()
}

/// The pictures in [document] wider than [width] css px, each made to fit. Not in a table: there
/// they hold the layout open, which falls apart without.
fn fit_images(document: &HtmlDocument, width: f32) -> Vec<(NodeId, String)> {
    let doc = document.as_ref();
    let mut images = Vec::new();
    let mut stack = vec![doc.root_element().id];
    while let Some(id) = stack.pop() {
        let Some(node) = doc.get_node(id) else { continue };
        if is_image(node) && node.final_layout().size.width > width {
            images.push((id, "max-width: 100% !important; min-width: 0 !important; height: auto !important".to_string()));
        }
        if !node.data.is_element_with_tag_name(&local_name!("table")) {
            stack.extend(node.children.iter().copied());
        }
    }
    images
}

fn is_image(node: &Node) -> bool {
    node.data.is_element_with_tag_name(&local_name!("img"))
}

/// Gives each of the nodes the `style` on top of its own. Only before [document] is laid out for the first time:
/// Blitz does not build the boxes of a table that turns into a block later.
fn set_styles(document: &mut HtmlDocument, styles: &[(NodeId, String)]) {
    let mut mutator = document.as_mut().mutate();
    for (id, style) in styles {
        // Added to what the node has.
        let own = mutator.doc.get_node(*id).and_then(|node| node.attr(local_name!("style"))).unwrap_or_default();
        let style = format!("{own}; {style}");
        mutator.set_attribute(*id, QualName::new(None, ns!(), local_name!("style")), &style);
    }
}

/// The right edge of the widest box in [node], in css px from the left of the document, when
/// [node] starts at [left].
///
/// The root's scroll width misses what hangs out of a table cell: a table `width="100%"` with a
/// 775 px table in it is as wide as the viewport for Blitz -- a browser grows it to its content --
/// and the inner one runs out of it uncounted. A box that clips its content (`overflow: hidden`,
/// the hidden preview line of a newsletter) counts with its own width only.
fn right_edge(node: &Node, left: f32) -> f32 {
    let layout = node.final_layout();
    let left = left + layout.location.x;
    let own = left + layout.size.width;
    let clips = node.layout_style().overflow().x != Overflow::Visible;
    if clips {
        return own;
    }
    let children = node.layout_children.borrow();
    // Out of the flow a box is placed against its containing block, and listed with it instead.
    let in_flow = children.iter().flatten().map(|&id| node.with(id))
        .filter(|child| child.oof_containing_block.get().is_none());
    let hoisted = node.hoisted_children.borrow();
    let out_of_flow = hoisted.iter().map(|&id| node.with(id));
    in_flow.chain(out_of_flow).fold(own, |right, child| right.max(right_edge(child, left)))
}

/// How far the text of [document] keeps from the edges of the mail, in css px: the least distance
/// of any line, left or right. [scale] is the device px per css px it was laid out at.
///
/// The text rather than the boxes: a mail may well colour its background or show a picture from
/// edge to edge, and has its own margin all the same. What nobody sees -- the preview line of a
/// newsletter, in a box without a height -- does not count. Endless for a mail without text.
fn text_inset(document: &HtmlDocument, scale: f32) -> f32 {
    fn visit(node: &Node, left: f32, width: f32, scale: f32) -> f32 {
        let layout = node.final_layout();
        let left = left + layout.location.x;
        if let Some(style) = node.primary_styles() {
            let clips = node.layout_style().overflow().x != Overflow::Visible;
            let unseen = style.clone_opacity() == 0.0
                || style.clone_visibility() != Visibility::Visible
                || style.clone_font_size().computed_size().px() <= UNSEEN_FONT_SIZE
                || (clips && (layout.size.height <= 1.0 || layout.size.width <= 1.0));
            if unseen {
                return f32::INFINITY;
            }
        }
        let mut inset = f32::INFINITY;
        if let Some(text) = node.element_data().and_then(|element| element.inline_layout_data.as_deref()) {
            let start = left + layout.border.left + layout.padding.left;
            for line in text.layout.lines() {
                let metrics = line.metrics();
                let has_text = text.text.get(line.text_range())
                    .is_some_and(|text| text.chars().any(|c| c.is_alphanumeric()));
                if !has_text {
                    continue;
                }
                let from = start + metrics.offset / scale;
                let to = from + (metrics.advance - metrics.hanging_advance) / scale;
                inset = inset.min(from).min(width - to);
            }
        }
        node.layout_children.borrow().iter().flatten()
            .fold(inset, |inset, &id| inset.min(visit(node.with(id), left, width, scale)))
    }

    let root = document.as_ref().root_element();
    visit(root, 0.0, root.final_layout().size.width, scale).max(0.0)
}

/// A viewport [css_width] css px wide and [aspect] times as tall, rendered [width] device px wide.
fn viewport(width: u32, css_width: f32, aspect: f32) -> Viewport {
    let height = (width as f32 * aspect).round() as u32;
    Viewport::new(width, height, width as f32 / css_width, ColorScheme::Light)
}

/// Lets the words no screen has room for -- a url, a token -- break anywhere, where they stand.
///
/// `overflow-wrap: break-word` on the whole mail breaks them as well, but not in a table: there a
/// column is never narrower than its longest word, and one url makes the whole mail as wide as
/// itself. `anywhere` does not count the word, and is kept to where it is needed: on all text, the
/// columns of a table would be squeezed down to single letters.
fn break_long_words(document: &mut HtmlDocument) {
    let doc = document.as_ref();
    let mut holders = Vec::new();
    let mut stack = vec![doc.root_element().id];
    while let Some(id) = stack.pop() {
        let Some(node) = doc.get_node(id) else { continue };
        stack.extend(node.children.iter().copied());
        let has_long_word = node.children.iter().filter_map(|&child| doc.get_node(child)).any(|child| {
            child.text_data().is_some_and(|text| {
                text.content.split_whitespace().any(|word| word.chars().count() > LONG_WORD)
            })
        });
        if has_long_word {
            holders.push((id, "overflow-wrap: anywhere !important".to_string()));
        }
    }
    set_styles(document, &holders);
}

/// A document laid out, and how much room its content takes, in css px.
struct LaidOut {
    document: HtmlDocument,
    /// What it was given on either side.
    padding: f32,
    content_width: f32,
    content_height: f32,
}

impl LaidOut {
    /// [html] laid out [css_width] css px wide, to be rendered [width] device px wide. With [fit],
    /// what is wider than that is made to fit, as far as that leaves it readable. [padding] is left
    /// free on either side.
    fn new(html: &str, width: u32, css_width: f32, aspect: f32, padding: f32, fit: bool) -> LaidOut {
        // Every time made anew from the same html, so its nodes have the same ids, and given the
        // styles before it is laid out, see set_styles.
        let lay_out = |styles: &[&[(NodeId, String)]]| {
            let mut document = HtmlDocument::from_html(
                html,
                DocumentConfig {
                    base_url: Some(BASE_URL.into()),
                    net_provider: Some(Arc::new(DataUrlsOnly) as _),
                    viewport: Some(viewport(width, css_width, aspect)),
                    ..Default::default()
                },
            );
            break_long_words(&mut document);
            if padding > 0.0 {
                // Around the body, not in it: a body as wide as 100% would grow by it.
                let root = document.as_ref().root_element().id;
                set_styles(&mut document, &[(root, format!("padding: 0 {padding}px !important"))]);
            }
            styles.iter().for_each(|styles| set_styles(&mut document, styles));
            let (content_width, content_height) = settle(&mut document, padding);
            LaidOut { document, padding, content_width, content_height }
        };
        let fits = |laid_out: &LaidOut| laid_out.content_width <= css_width + 0.5;

        let mut plain = lay_out(&[]);
        let tables = tables_without_cells(&plain.document);
        if !tables.is_empty() {
            plain = lay_out(&[&tables]);
        }
        if !fit || fits(&plain) {
            return plain;
        }

        let room = css_width - 2.0 * padding;
        let images = fit_images(&plain.document, room);
        let boxes = boxes_wider_than(&plain.document, room);
        if images.is_empty() && boxes.is_empty() {
            return plain;
        }
        let shrunk = lay_out(&[&tables, &images, &shrink(&plain.document, &boxes)]);
        if fits(&shrunk) {
            return shrunk;
        }
        let zoom = zoom_out(&plain.document, &boxes, plain.content_width - css_width);
        if !zoom.is_empty() {
            let zoomed = lay_out(&[&tables, &images, &zoom]);
            if zoomed.content_width < shrunk.content_width {
                return zoomed;
            }
        }
        shrunk
    }
}

/// A mail laid out, ready to be rendered a tile at a time.
pub struct Mail {
    document: HtmlDocument,
    /// Device px per css px.
    scale: f32,
    /// How wide it is rendered, in device px.
    pub width: u32,
    /// How tall it is, in device px: the mail, or the viewport where the mail is shorter.
    pub height: u32,
}

impl Mail {
    /// [html] laid out for a screen [css_width] css px wide and [viewport_height] css px tall, to be
    /// rendered [css_width] × [scale] device px wide.
    ///
    /// As wide as the screen where the mail can be, so its text is as large as it asks for. A mail
    /// that does not fit is zoomed out, and one that needs [DESIGN_WIDTH] or more gets that width
    /// from the start: it is made for it, and squeezing it only breaks it.
    ///
    /// Its text keeps clear of the edges of the screen: where a mail does not see to that itself,
    /// it gets the margin the app gives its own text.
    pub fn open(html: &str, css_width: u32, viewport_height: u32, scale: f32) -> Mail {
        let html = format!("{FIXES}{html}");
        let screen = css_width as f32;
        let width = (screen * scale).round() as u32;
        let aspect = viewport_height as f32 / screen;

        let mail = Mail::lay_out(&html, width, screen, aspect, 0.0);
        let inset = text_inset(&mail.document, mail.scale) * mail.scale / scale;
        if inset >= OWN_INSET {
            return mail;
        }
        Mail::lay_out(&html, width, screen, aspect, INSET - inset)
    }

    /// See [open]; with [padding] css px of the screen on either side of the mail.
    fn lay_out(html: &str, width: u32, screen: f32, aspect: f32, padding: f32) -> Mail {
        let mut css_width = screen;
        let mut laid_out = LaidOut::new(html, width, css_width, aspect, padding, css_width < DESIGN_WIDTH);
        if css_width < DESIGN_WIDTH && laid_out.content_width >= DESIGN_WIDTH {
            css_width = DESIGN_WIDTH;
            // As wide on the screen as it would be there.
            laid_out = LaidOut::new(html, width, css_width, aspect, padding * css_width / screen, false);
        }
        let LaidOut { mut document, padding, content_width, mut content_height } = laid_out;

        // Wider than it was laid out for -- a table of a fixed width, a picture -- it is laid out
        // again as wide as it is and zoomed out into the same px, the way a browser shows a page
        // that does not fit: rather than cut off on the right.
        if content_width > css_width + 0.5 {
            css_width = content_width.ceil();
            document.as_mut().set_viewport(viewport(width, css_width, aspect));
            content_height = settle(&mut document, padding).1;
        }

        let scale = width as f32 / css_width;
        let height = (content_height * scale).ceil().max(1.0) as u32;
        Mail { document, scale, width, height }
    }

    /// The rows [top] to [top] + [height] of it, in device px, as RGBA on white.
    pub fn render(&mut self, top: u32, height: u32) -> Vec<u8> {
        let width = self.width;
        let scale = self.scale;
        // Scrolled to the tile: what lies outside it is not even visited.
        self.document
            .as_mut()
            .set_viewport_scroll(blitz_dom::Point { x: 0.0, y: top as f64 / scale as f64 });
        let document = &mut self.document;
        render_to_buffer::<VelloCpuImageRenderer, _>(
            |scene| {
                scene.fill(
                    Fill::NonZero,
                    Default::default(),
                    Color::WHITE,
                    Default::default(),
                    &Rect::new(0.0, 0.0, width as f64, height as f64),
                );
                paint_scene(scene, document.as_mut(), scale as f64, width, height, 0, 0);
            },
            width,
            height,
        )
    }

    /// The `href` of the link at [x], [y] in device px of the whole mail, if there is one.
    pub fn link_at(&mut self, x: f32, y: f32) -> Option<String> {
        let document = self.document.as_mut();
        document.set_viewport_scroll(blitz_dom::Point { x: 0.0, y: 0.0 });
        let hit = document.hit(x / self.scale, y / self.scale)?;
        let mut node = document.get_node(hit.node_id);
        while let Some(current) = node {
            if current.data.is_element_with_tag_name(&local_name!("a")) {
                if let Some(href) = current.attr(local_name!("href")) {
                    return Some(href.to_string());
                }
            }
            node = current.parent.and_then(|parent| document.get_node(parent));
        }
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// How wide [html] is laid out on a phone, in css px.
    fn width_on_phone(html: &str) -> f32 {
        let mail = Mail::open(html, 400, 640, 2.0);
        mail.width as f32 / mail.scale
    }

    #[test]
    fn plain_text_is_as_wide_as_the_screen() {
        assert_eq!(width_on_phone("<body style='font-size: 12px'><p>Hello there</p>"), 400.0);
    }

    #[test]
    fn a_long_word_breaks_rather_than_zooming_the_mail_out() {
        let word = "0123456789".repeat(100);
        assert_eq!(width_on_phone(&format!("<div>{word}</div>")), 400.0);
        assert_eq!(width_on_phone(&format!("<table><tr><td>Link</td><td>{word}</td></tr></table>")), 400.0);
        assert_eq!(width_on_phone(&format!("<pre>{}</pre>", "a line ".repeat(100))), 400.0);
    }

    #[test]
    fn a_fixed_width_gives_way_where_its_content_does() {
        let fixed = "<table width='100%'><tr><td><table width='600'><tr><td>Text</td></tr></table></td></tr></table>";
        assert_eq!(width_on_phone(fixed), 400.0);
        assert_eq!(width_on_phone("<div style='width: 600px'>Text</div>"), 400.0);
    }

    #[test]
    fn a_reply_is_not_zoomed_out_for_what_it_quotes() {
        let quoted = "<table width='600'><tr><td><div style='width: 580px'>Newsletter</div></td></tr></table>";
        let held_open = quoted.replace("<div", "<img width='580' height='10'><div");
        assert!(width_on_phone(&format!("<p>{}</p>{held_open}", "My answer. ".repeat(20))) < 410.0);
    }

    /// How far the text of [html] is from the edges of a phone, in css px.
    fn inset_on_phone(html: &str) -> f32 {
        let mail = Mail::open(html, 400, 640, 2.0);
        text_inset(&mail.document, mail.scale) * mail.scale / 2.0
    }

    #[test]
    fn a_mail_without_a_margin_gets_the_apps() {
        let text = "Some words to fill a few lines with. ".repeat(20);
        for html in [format!("<p>{text}</p>"), format!("<body style='margin: 0; width: 100%'>{text}")] {
            let inset = inset_on_phone(&html);
            assert!((INSET - 0.5..INSET + 12.0).contains(&inset), "{inset}");
            assert_eq!(width_on_phone(&html), 400.0);
        }
    }

    #[test]
    fn a_mail_with_a_margin_keeps_it() {
        let text = "Some words to fill a few lines with. ".repeat(20);
        let hidden = "<div style='max-height: 0; overflow: hidden'>A preview</div>";
        let html = format!("<body style='margin: 0'>{hidden}<div style='background: red; padding: 14px'>{text}</div>");
        assert_eq!(inset_on_phone(&html).round(), 14.0);
    }

    #[test]
    fn a_layout_that_needs_its_width_keeps_it() {
        let column = "<td><div style='width: 350px; height: 10px'></div></td>";
        assert!(width_on_phone(&format!("<table><tr>{column}{column}</tr></table>")) >= DESIGN_WIDTH);
    }
}
