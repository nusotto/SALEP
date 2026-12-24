//! What happens between two clips, as small programs for the GPU.
//!
//! Each gets the two layers as pictures of the whole canvas. It must show exactly the first when
//! `at` is 0 and exactly the second when it is 1, and nothing where both are empty.

use salep_core::transition::TransitionKind::{self, *};

use crate::things;

const HEAD: &str = "#version 300 es
precision highp float;
// Whole numbers would otherwise be cut to 16 bits, which spoils the noise below.
precision highp int;
uniform sampler2D first;
uniform sampler2D second;
// From 0 to 1.
uniform float at;
// Width by height of the canvas.
uniform float ratio;
in vec2 uv;
out vec4 color;

const float PI = 3.14159265;

// Points are counted from the top left, from 0 to 1 both ways.
vec4 before(vec2 p) { return texture(first, vec2(p.x, 1.0 - p.y)); }
vec4 after(vec2 p) { return texture(second, vec2(p.x, 1.0 - p.y)); }

bool inside(vec2 p) { return all(greaterThanEqual(p, vec2(0.0))) && all(lessThan(p, vec2(1.0))); }

// Starts and stops gently.
float ease(float t) { return t * t * (3.0 - 2.0 * t); }

// Whether an edge that travels from 0 to 1 has come past d, softened over w on either side.
float passed(float d, float t, float w) {
    float edge = mix(-w, 1.0 + w, t);
    return 1.0 - smoothstep(edge - w, edge + w, d);
}

// A number between 0 and 1 for every whole point, the same on every GPU.
float chance(vec2 cell) {
    uvec2 c = uvec2(ivec2(cell));
    uint h = c.x * 1597334677u ^ c.y * 3812015801u;
    h = (h ^ (h >> 15)) * 2246822519u;
    h ^= h >> 13;
    return float(h & 0xFFFFu) / 65536.0;
}

// The same with soft passages in between.
float cloud(vec2 p) {
    vec2 i = floor(p);
    vec2 f = p - i;
    f = f * f * (3.0 - 2.0 * f);
    vec2 r = vec2(1.0, 0.0);
    float top = mix(chance(i), chance(i + r.xy), f.x);
    float bottom = mix(chance(i + r.yx), chance(i + r.xx), f.x);
    return mix(top, bottom, f.y);
}
";

const CROSSFADE: &str = "
void main() { color = mix(before(uv), after(uv), at); }";

/// The pictures change places while all is dark, or bright.
const FADE: &str = "
void main() {
    vec4 c = mix(before(uv), after(uv), smoothstep(0.42, 0.58, at));
    float shown = ease(abs(2.0 * at - 1.0));
    color = vec4(mix(THROUGH * c.a, c.rgb, shown), c.a);
}";

const BLUR: &str = "
vec4 soft(sampler2D picture, float reach) {
    float sharp = log2(max(reach * float(textureSize(picture, 0).y) * 0.35, 1.0));
    vec4 sum = vec4(0.0);
    for (int i = 0; i < 24; i++) {
        float far = sqrt((float(i) + 0.5) / 24.0) * reach;
        float turn = float(i) * 2.39996;
        vec2 p = uv + far * vec2(cos(turn) / ratio, sin(turn));
        sum += textureLod(picture, vec2(p.x, 1.0 - p.y), sharp);
    }
    return sum / 24.0;
}
void main() {
    float reach = 0.12 * max(sin(PI * at), 0.0);
    float k = smoothstep(0.3, 0.7, at);
    color = vec4(0.0);
    if (k < 1.0) color += soft(first, reach) * (1.0 - k);
    if (k > 0.0) color += soft(second, reach) * k;
}";

const PUSH: &str = "
void main() {
    vec2 p = uv - WAY * ease(at);
    color = inside(p) ? before(p) : after(p + WAY);
}";

const WIPE: &str = "
void main() {
    float d = 0.5 + dot(uv - 0.5, WAY);
    color = mix(before(uv), after(uv), passed(d, ease(at), 0.012));
}";

const CIRCLE: &str = "
void main() {
    vec2 wide = vec2(ratio, 1.0);
    float d = length((uv - 0.5) * wide) / length(0.5 * wide);
    color = mix(before(uv), after(uv), passed(d, ease(at), 0.012));
}";

const CLOCK: &str = "
void main() {
    // The hand has no direction right at the centre.
    vec2 q = (uv - 0.5) * vec2(ratio, 1.0) + 1e-5;
    float d = fract(atan(q.x, -q.y) / (2.0 * PI));
    color = mix(before(uv), after(uv), passed(d, at, 0.004));
}";

/// The old picture parts in the middle, and the new one behind it comes out of the shade.
const DOOR: &str = "
void main() {
    float open = ease(at);
    vec2 half_way = vec2(0.5 * open, 0.0);
    if (uv.x < 0.5 - half_way.x) {
        color = before(uv + half_way);
    } else if (uv.x >= 0.5 + half_way.x) {
        color = before(uv - half_way);
    } else {
        vec4 c = after(uv);
        color = vec4(c.rgb * mix(0.35, 1.0, open), c.a);
    }
}";

/// Slats that turn over one after another, from the top.
const BLINDS: &str = "
void main() {
    const float SLATS = 9.0;
    float y = uv.y * SLATS;
    float d = (fract(y) + 0.5 * floor(y) / SLATS) / 1.5;
    color = mix(before(uv), after(uv), passed(d, ease(at), 0.015));
}";

/// One flight forward: past the old picture, up to the new one behind it.
const ZOOM: &str = "
void main() {
    float s = ease(at);
    vec2 c = uv - 0.5;
    vec2 far = 0.5 + c / exp2(2.0 * (s - 1.0));
    color = before(0.5 + c / exp2(2.0 * s));
    vec4 next = after(far);
    if (inside(far)) color = mix(color, next, smoothstep(0.0, 0.3, at));
}";

const SPIN: &str = "
vec2 turned(float angle) {
    float c = cos(angle);
    float s = sin(angle);
    // As large as it takes to fill the canvas at this angle.
    float size = abs(c) + max(ratio, 1.0 / ratio) * abs(s);
    vec2 q = (uv - 0.5) * vec2(ratio, 1.0) / size;
    return 0.5 + vec2(c * q.x + s * q.y, c * q.y - s * q.x) / vec2(ratio, 1.0);
}
void main() {
    float angle = PI * ease(at);
    color = mix(before(turned(angle)), after(turned(angle - PI)), smoothstep(0.4, 0.6, at));
}";

const PIXELATE: &str = "
void main() {
    // In steps, so that the blocks do not crawl.
    float side = 0.1 * floor(6.0 * max(sin(PI * at), 0.0) + 0.5) / 6.0;
    vec2 p = uv;
    float coarse = 0.0;
    if (side > 0.0) {
        vec2 cell = vec2(side / ratio, side);
        p = clamp((floor((uv - 0.5) / cell) + 0.5) * cell + 0.5, 0.0, 1.0);
        coarse = log2(max(side * float(textureSize(first, 0).y) * 0.5, 1.0));
    }
    p.y = 1.0 - p.y;
    color = mix(textureLod(first, p, coarse), textureLod(second, p, coarse), smoothstep(0.45, 0.55, at));
}";

const DISSOLVE: &str = "
void main() {
    vec2 q = uv * vec2(ratio, 1.0);
    float d = 0.4 * chance(floor(q * 150.0)) + 0.6 * cloud(q * 7.0);
    color = mix(before(uv), after(uv), passed(d, at, 0.01));
}";

/// The new picture drops onto the old one, which gives way like a spring.
const BOUNCE: &str = "
float drop(float t) {
    if (t < 1.0 / 2.75) return 7.5625 * t * t;
    if (t < 2.0 / 2.75) { t -= 1.5 / 2.75; return 7.5625 * t * t + 0.75; }
    if (t < 2.5 / 2.75) { t -= 2.25 / 2.75; return 7.5625 * t * t + 0.9375; }
    t -= 2.625 / 2.75;
    return 7.5625 * t * t + 0.984375;
}
void main() {
    float down = drop(at);
    vec4 old = before(vec2(uv.x, (uv.y - down) / max(1.0 - down, 1e-4)));
    vec4 new_one = after(vec2(uv.x, uv.y + 1.0 - down));
    color = uv.y < down ? new_one : old;
}";

const JELLY: &str = "
void main() {
    float swing = max(sin(PI * at), 0.0);
    vec2 wave = vec2(sin(uv.y * 8.0 + at * 20.0), sin(uv.x * 7.0 + at * 16.0 + 1.0));
    // A little larger while it wobbles, which keeps the edges out of sight.
    vec2 p = 0.5 + (uv - 0.5) * (1.0 - 0.17 * swing) + 0.08 * swing * wave;
    color = mix(before(p), after(p), smoothstep(0.3, 0.7, at));
}";

/// The old picture runs down, washed away in thick drops, some sooner than others.
const MELT: &str = "
void main() {
    float x = uv.x * ratio;
    float drops = x * 5.0 + 1.5 * cloud(vec2(x * 3.0, 5.0));
    float g = 2.0 * fract(drops) - 1.0;
    // Each drop is round at its lower end.
    float wait = 0.6 * chance(vec2(floor(drops), 2.0)) + 0.4 * (1.0 - sqrt(1.0 - g * g));
    float t = clamp((at - 0.5 * wait) / 0.5, 0.0, 1.0);
    float down = t * sqrt(t);
    vec4 old = before(vec2(uv.x, uv.y - down));
    float rim = 0.35 * (1.0 - smoothstep(0.0, 0.06, uv.y - down)) * step(1e-4, down);
    color = uv.y < down ? after(uv) : vec4(old.rgb * (1.0 - rim), old.a);
}";

/// A cartoon eye that blinks twice and then sees something else.
const BLINK: &str = "
void main() {
    float open = at < 0.22 ? 1.0 - at / 0.22
        : at < 0.36 ? 0.5 * (at - 0.22) / 0.14
        : at < 0.5 ? 0.5 * (0.5 - at) / 0.14
        : (at - 0.5) / 0.5;
    vec4 c = mix(before(uv), after(uv), step(0.5, at));
    vec2 q = abs(2.0 * uv - 1.0);
    float lid = ease(open) * 2.2 * (1.0 - 0.5 * q.x * q.x);
    color = vec4(c.rgb * (1.0 - smoothstep(lid - 0.05, lid, q.y)), c.a);
}";

/// The program for one kind of transition.
pub fn source(kind: TransitionKind) -> String {
    const LEFT: &str = "vec2(-1.0, 0.0)";
    const RIGHT: &str = "vec2(1.0, 0.0)";
    const UP: &str = "vec2(0.0, -1.0)";
    const DOWN: &str = "vec2(0.0, 1.0)";
    let way = |way: &str, body: &str| format!("const vec2 WAY = {way};{body}");
    let through = |light: &str| format!("const vec3 THROUGH = vec3({light});{FADE}");
    let thing = |body: &str| format!("{}{body}", things::SPACE);
    let card = |pose: &str| thing(&format!("{pose}{}", things::CARD));
    let body = match kind {
        Crossfade => CROSSFADE.into(),
        FadeBlack => through("0.0"),
        FadeWhite => through("1.0"),
        Blur => BLUR.into(),
        PushLeft => way(LEFT, PUSH),
        PushRight => way(RIGHT, PUSH),
        PushUp => way(UP, PUSH),
        PushDown => way(DOWN, PUSH),
        WipeLeft => way(LEFT, WIPE),
        WipeRight => way(RIGHT, WIPE),
        WipeUp => way(UP, WIPE),
        WipeDown => way(DOWN, WIPE),
        Circle => CIRCLE.into(),
        Clock => CLOCK.into(),
        Door => DOOR.into(),
        Blinds => BLINDS.into(),
        Zoom => ZOOM.into(),
        Spin => SPIN.into(),
        Pixelate => PIXELATE.into(),
        Dissolve => DISSOLVE.into(),
        Bounce => BOUNCE.into(),
        Jelly => JELLY.into(),
        Melt => MELT.into(),
        Blink => BLINK.into(),
        Tumble => card(things::TUMBLE),
        Fling => card(things::FLING),
        Leaf => card(things::LEAF),
        Twirl => card(things::TWIRL),
        Nail => card(things::NAIL),
        Page => thing(things::PAGE),
        Fold => thing(things::FOLD),
        Shatter => thing(things::SHATTER),
    };
    format!("{HEAD}{body}")
}

/// Whether it shows the pictures much smaller than they are, and needs them smoothed for that.
pub fn looks_from_afar(kind: TransitionKind) -> bool {
    matches!(kind, Blur | Pixelate | Zoom | Tumble | Fling | Leaf | Twirl)
}

#[cfg(test)]
mod tests {
    use salep_core::transition::TransitionKind::{self, *};

    use crate::compositor::{DrawItem, Passing, Picture};
    use crate::stage::*;

    const SIZE: (u32, u32) = (96, 54);

    /// Two pictures full of detail that have no colour in common, over a magenta canvas.
    struct Pair {
        stage: Stage,
        old: glow::Texture,
        new: glow::Texture,
    }

    impl Pair {
        fn new() -> Self {
            Self::of(SIZE)
        }

        fn of(size: (u32, u32)) -> Self {
            let stage = Stage::new(size);
            let grid = |colour: fn(u32, u32) -> [u8; 4]| {
                let pixels: Vec<_> =
                    (0..size.1).flat_map(|y| (0..size.0).map(move |x| colour(x, y))).collect();
                stage.picture(size.0, size.1, &pixels)
            };
            let old = grid(|x, y| [255, (x * 2) as u8, (y * 2) as u8, 255]);
            let new = grid(|x, y| [0, 255 - (x * 2) as u8, 100 + (y * 2).min(155) as u8, 255]);
            Self { stage, old, new }
        }

        fn whole(&self, texture: glow::Texture) -> Option<DrawItem> {
            let (w, h) = self.stage.size;
            Some(item(texture, quad(0.0, 0.0, w as f32, h as f32)))
        }

        fn show(&self, picture: Picture) -> Vec<[u8; 4]> {
            self.stage.compositor.draw(self.stage.size, self.stage.size, 0xFFFF_00FF, &[picture]);
            self.stage.all()
        }

        fn plain(&self, texture: glow::Texture) -> Vec<[u8; 4]> {
            self.show(Picture::One(self.whole(texture).unwrap()))
        }

        fn at(&self, kind: TransitionKind, at: f32) -> Vec<[u8; 4]> {
            let (from, to) = (self.whole(self.old), self.whole(self.new));
            self.show(Picture::Passing(Passing { from, to, kind, at }))
        }
    }

    /// The share of pixels that differ by more than a rounding error.
    fn difference(a: &[[u8; 4]], b: &[[u8; 4]]) -> f32 {
        let differ = |(a, b): &(&[u8; 4], &[u8; 4])| a.iter().zip(*b).any(|(a, b)| a.abs_diff(*b) > 2);
        a.iter().zip(b).filter(differ).count() as f32 / a.len() as f32
    }

    #[test]
    fn each_begins_with_the_old_picture_and_ends_with_the_new() {
        let pair = Pair::new();
        let (old, new) = (pair.plain(pair.old), pair.plain(pair.new));
        for kind in TransitionKind::ALL {
            let (first, last) = (pair.at(kind, 0.0), pair.at(kind, 1.0));
            assert_eq!(difference(&first, &old), 0.0, "{kind:?} begins with something else");
            assert_eq!(difference(&last, &new), 0.0, "{kind:?} ends with something else");
        }
    }

    #[test]
    fn each_is_something_of_its_own_on_the_way() {
        let pair = Pair::new();
        let mut seen: Vec<(Option<TransitionKind>, _)> =
            [pair.old, pair.new].map(|t| (None, [pair.plain(t), pair.plain(t)].concat())).into();
        for kind in TransitionKind::ALL {
            // A card can be seen from its edge for a moment, which is hardly at all.
            let part_way = [0.35, 0.6].map(|at| pair.at(kind, at)).concat();
            for (other, picture) in &seen {
                let share = difference(&part_way, picture);
                assert!(share > 0.05, "{kind:?} looks like {other:?}: {share}");
            }
            seen.push((Some(kind), part_way));
        }
    }

    #[test]
    fn full_pictures_never_let_the_canvas_through() {
        let pair = Pair::new();
        for kind in TransitionKind::ALL {
            for step in 1..30 {
                let picture = pair.at(kind, step as f32 / 30.0);
                // The canvas has a lot of blue and red and no green, which neither picture has.
                let hole = picture.iter().position(|p| p[0] > 200 && p[1] < 60 && p[2] > 200);
                assert_eq!(hole, None, "{kind:?} has a hole at step {step}");
            }
        }
    }

    #[test]
    fn empty_pictures_leave_the_tracks_below_alone() {
        let pair = Pair::new();
        let canvas = pair.show(Picture::One(item(pair.old, quad(0.0, 0.0, 0.0, 0.0))));
        for kind in TransitionKind::ALL {
            for at in [0.1, 0.35, 0.5, 0.8] {
                let picture = pair.show(Picture::Passing(Passing { from: None, to: None, kind, at }));
                assert_eq!(difference(&picture, &canvas), 0.0, "{kind:?} at {at}");
            }
        }
    }

    #[test]
    fn pushes_and_wipes_go_where_they_say() {
        let pair = Pair::new();
        let (left, right, top, bottom) = ((20, 27), (76, 27), (48, 13), (48, 40));
        let is_new = |picture: &[[u8; 4]], (x, y): (u32, u32)| picture[(y * SIZE.0 + x) as usize][0] == 0;
        // Halfway, the new picture is on the side it comes from.
        for (kind, new, old) in [
            (PushLeft, right, left),
            (PushRight, left, right),
            (PushUp, bottom, top),
            (PushDown, top, bottom),
            (WipeLeft, right, left),
            (WipeRight, left, right),
            (WipeUp, bottom, top),
            (WipeDown, top, bottom),
        ] {
            let half = pair.at(kind, 0.5);
            assert!(is_new(&half, new) && !is_new(&half, old), "{kind:?}");
        }
        // A push moves the pictures and a wipe does not.
        let pixel = |kind, x: u32| pair.at(kind, 0.5)[(27 * SIZE.0 + x) as usize][1];
        assert!(pixel(PushLeft, 20).abs_diff((20 + 48) * 2) <= 2);
        assert!(pixel(WipeLeft, 20).abs_diff(20 * 2) <= 2);
    }

    #[test]
    fn circles_are_round_on_any_canvas() {
        let pair = Pair::new();
        let half = pair.at(Circle, 0.4);
        let new = |x: u32, y: u32| half[(y * SIZE.0 + x) as usize][0] < 128;
        let across = (0..SIZE.0).filter(|x| new(*x, SIZE.1 / 2)).count();
        let down = (0..SIZE.1).filter(|y| new(SIZE.0 / 2, *y)).count();
        assert!(across > 10 && across.abs_diff(down) <= 2, "{across} across, {down} down");
    }

    #[test]
    fn fades_go_through_black_and_white() {
        let pair = Pair::new();
        assert!(pair.at(FadeBlack, 0.5).iter().all(|p| *p == BLACK));
        assert!(pair.at(FadeWhite, 0.5).iter().all(|p| *p == WHITE));
    }

    const THINGS: [TransitionKind; 8] = [Tumble, Fling, Leaf, Twirl, Nail, Page, Fold, Shatter];

    #[test]
    fn things_go_and_leave_the_new_picture_lying_where_it_is() {
        let pair = Pair::new();
        let new = pair.plain(pair.new);
        for kind in THINGS {
            let in_place = |at: f32| {
                // Only the new picture is without red.
                let picture = pair.at(kind, at);
                let shown = || picture.iter().zip(&new).filter(|(p, _)| p[0] == 0);
                let moved =
                    shown().filter(|(p, new)| (0..3).any(|i| p[i] > new[i].saturating_add(2))).count();
                assert_eq!(moved, 0, "{kind:?} moves the new picture at {at}");
                shown().count() as f32 / new.len() as f32
            };
            assert!(in_place(0.03) < 0.2, "{kind:?} starts with a jump");
            assert!(in_place(0.45) > 0.1, "{kind:?} hides the new picture");
            assert!(in_place(0.97) > 0.85, "{kind:?} is not gone in time");
        }
    }

    #[test]
    fn things_are_gone_before_the_end_on_any_canvas() {
        for size in [(54, 96), (72, 72), (96, 54), (126, 54)] {
            let pair = Pair::of(size);
            let new = pair.plain(pair.new);
            let late = THINGS.map(|kind| (kind, difference(&pair.at(kind, 0.985), &new)));
            assert!(late.iter().all(|(_, left)| *left < 0.02), "on {size:?} there is left: {late:?}");
        }
    }

    #[test]
    fn a_tumbling_card_tips_over_backwards() {
        let pair = Pair::new();
        let row = |picture: &[[u8; 4]], y: u32| {
            (0..SIZE.0).filter(|x| picture[(y * SIZE.0 + x) as usize][0] > 127).count()
        };
        let early = pair.at(Tumble, 0.1);
        let (top, bottom) = (row(&early, 10), row(&early, 44));
        assert!(top > 60 && top + 3 < bottom, "the top goes away first: {top} above, {bottom} below");
        let thin = pair.at(Tumble, 0.36);
        let seen = (0..SIZE.1).filter(|y| row(&thin, *y) > 5).count();
        assert!(seen < 8, "seen from its edge, it is {seen} rows high");
        // Blue counts the rows of the old picture.
        let later = pair.at(Tumble, 0.55);
        let blue = |y: u32| later[(y * SIZE.0 + SIZE.0 / 2) as usize][2];
        assert!(blue(23) > blue(30) + 15, "upside down: {} above {}", blue(23), blue(30));
        let wide = (0..SIZE.1).map(|y| row(&later, y)).max().unwrap();
        assert!((35..52).contains(&wide), "{wide} wide");
    }

    #[test]
    fn pages_and_folded_pictures_have_a_back_of_paper() {
        let pair = Pair::new();
        for kind in [Page, Fold] {
            let paper = pair.at(kind, 0.45).iter().filter(|p| p[..3].iter().all(|c| *c > 150)).count();
            assert!(paper > 200, "{kind:?} shows {paper} pixels of paper");
        }
    }

    #[test]
    fn glass_cracks_before_it_falls() {
        let pair = Pair::new();
        let share = difference(&pair.at(Shatter, 0.09), &pair.plain(pair.old));
        assert!((0.01..0.4).contains(&share), "{share} of it is cracked");
    }
}
