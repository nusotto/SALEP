//! Transitions in which the old picture is a thing: a card, a sheet of paper or a pane of glass.
//! It goes, and the new picture has been lying behind it all along.

/// Lengths are in heights of the canvas from its middle, with x to the right, y down and z away
/// from the viewer.
pub const SPACE: &str = "
// How far the viewer is from the canvas.
float eye() { return 1.6 * max(ratio, 1.0); }

// Turns that take the card with them. The first tips its top towards the viewer, the second its
// right side, and the last one turns it like a wheel, clockwise.
mat3 tipped(float a) {
    return mat3(1.0, 0.0, 0.0, 0.0, cos(a), sin(a), 0.0, -sin(a), cos(a));
}
mat3 swung(float a) {
    return mat3(cos(a), 0.0, -sin(a), 0.0, 1.0, 0.0, sin(a), 0.0, cos(a));
}
mat3 rolled(float a) {
    return mat3(cos(a), sin(a), 0.0, -sin(a), cos(a), 0.0, 0.0, 0.0, 1.0);
}

// Where the line of sight through q meets a card, counted from the middle of the card. The last
// number is 0 if that is behind the viewer.
vec3 met(vec2 q, vec3 middle, mat3 turn) {
    vec3 sight = vec3(q, eye());
    vec3 from = vec3(0.0, 0.0, -eye()) - middle;
    float slant = dot(sight, turn[2]);
    if (abs(slant) < 1e-5) slant = 1e-5;
    float far = -dot(from, turn[2]) / slant;
    vec3 p = from + far * sight;
    return vec3(dot(p, turn[0]), dot(p, turn[1]), step(0.0, far));
}

// How much of a pixel at p, as wide as w, lies in a box.
float covered(vec2 p, vec2 low, vec2 high, vec2 w) {
    vec2 part = clamp((high - p) / w + 0.5, 0.0, 1.0) + clamp((p - low) / w + 0.5, 0.0, 1.0) - 1.0;
    return max(part.x, 0.0) * max(part.y, 0.0);
}
vec2 breadth(vec2 p) {
    vec2 across = dFdx(p);
    vec2 down = dFdy(p);
    return max(sqrt(across * across + down * down), 1e-6);
}

// The back of a sheet that carries the old picture, which shines through a little.
vec4 paper(vec2 p) {
    vec4 c = before(clamp(p, 0.0, 1.0));
    return vec4(mix(vec3(0.95, 0.94, 0.91) * c.a, c.rgb, 0.1), c.a);
}
";

/// A card that moves as `pose` says, blurred by its own speed.
pub const CARD: &str = "
vec4 card(vec2 q, float t) {
    vec3 middle = vec3(0.0);
    mat3 turn = mat3(1.0);
    float size = 1.0;
    pose(t, middle, turn, size);
    vec2 side = max(size, 1e-3) * vec2(ratio, 1.0);
    vec3 p = met(q, middle, turn);
    float shown = covered(p.xy, -0.5 * side, 0.5 * side, breadth(p.xy)) * p.z;
    float light = 0.8 + 0.2 * abs(turn[2].z);
    return before(p.xy / side + 0.5) * vec4(vec3(light), 1.0) * shown;
}
void main() {
    vec2 q = (uv - 0.5) * vec2(ratio, 1.0);
    vec4 sum = vec4(0.0);
    for (int i = 0; i < 8; i++) sum += card(q, max(at - 0.0025 * float(i), 0.0));
    sum /= 8.0;
    color = sum + after(uv) * (1.0 - sum.a);
}";

/// Tips over backwards until it hangs upside down, small and far away, and then drops.
pub const TUMBLE: &str = "
void pose(float t, inout vec3 middle, inout mat3 turn, inout float size) {
    float f = min(t / 0.6, 1.0);
    float drop = max(t - 0.62, 0.0) / 0.34;
    float over = 1.0 - pow(1.0 - f, 1.4);
    float roll = 0.1 * sin(PI * min(1.5 * f, 1.0)) - 0.36 * smoothstep(0.35, 1.0, f) - 0.5 * drop * drop;
    turn = rolled(roll) * tipped(-2.27 * over - 1.2 * drop * drop);
    middle = vec3(0.0, 2.6 * drop * drop, 1.15 * eye() * smoothstep(0.0, 1.0, f));
}";

/// Leans back for a moment and is then flung away to the right, whirling like a disc.
pub const FLING: &str = "
void pose(float t, inout vec3 middle, inout mat3 turn, inout float size) {
    float lean = smoothstep(0.0, 0.3, t);
    float go = max(t - 0.18, 0.0) / 0.76;
    go *= go;
    turn = rolled(-0.25 * lean) * tipped(-0.95 * lean) * rolled(-0.2 * lean + 9.0 * go);
    float right = 2.9 * go * (0.5 * ratio + 0.75) - 0.12 * lean;
    middle = vec3(right, 0.1 * lean - 0.9 * go, eye() * (0.25 * lean + 0.7 * go));
}";

/// Sails down from side to side.
pub const LEAF: &str = "
void pose(float t, inout vec3 middle, inout mat3 turn, inout float size) {
    float loose = smoothstep(0.0, 0.3, t);
    float down = max(t - 0.1, 0.0) / 0.86;
    float swing = sin(13.0 * t) * loose;
    turn = rolled(0.55 * swing) * tipped(-0.75 * loose + 0.35 * cos(13.0 * t) * loose) * swung(0.5 * swing);
    middle = vec3(0.55 * swing * min(ratio, 1.0), 2.3 * down * down - 0.25 * abs(swing), 0.9 * eye() * loose);
}";

/// Spins on the spot, ever faster, until nothing is left of it.
pub const TWIRL: &str = "
void pose(float t, inout vec3 middle, inout mat3 turn, inout float size) {
    size = 1.0 - ease(min(t / 0.96, 1.0));
    turn = rolled(-0.3 * ease(t)) * tipped(-0.2 * ease(t)) * swung(18.0 * pow(t, 1.6));
}";

/// Hangs from two nails. One gives way, it swings from the other, and then that one goes too.
pub const NAIL: &str = "
void pose(float t, inout vec3 middle, inout mat3 turn, inout float size) {
    float swing = 11.0 * t;
    float drop = max(t - 0.62, 0.0) / 0.34;
    size = 1.0 - 0.22 * smoothstep(0.0, 0.4, t);
    vec3 nail = vec3(-0.32 * ratio, -0.45, 0.0) * size;
    // From level to the middle hanging straight below the nail.
    float rest = atan(-nail.x, -nail.y);
    float angle = rest * (1.0 - exp(-0.3 * swing) * (cos(swing) + 0.3 * sin(swing)));
    turn = rolled(angle + 0.5 * drop * drop);
    middle = nail - turn * nail + vec3(0.0, 1.9 * drop * drop, 0.0);
}";

/// The lower right corner is lifted, and the sheet is turned over to the upper left.
pub const PAGE: &str = "
void main() {
    const float ROLL = 0.11;
    float t = min(at / 0.97, 1.0);
    vec2 q = (uv - 0.5) * vec2(ratio, 1.0);
    vec2 half_side = 0.5 * vec2(ratio, 1.0);
    vec2 w = vec2(fwidth(uv.y));
    vec2 way = normalize(vec2(1.0, 0.55));
    float corner = dot(half_side, way);
    // The sheet lies flat up to here, and from here on it goes up, over and back.
    float lifted = mix(corner, -corner - 1.05 * ROLL, t * (0.85 + 0.15 * t));
    float s = dot(q, way) - lifted;
    float x = clamp(s / ROLL, 0.0, 1.0);
    float there = 1.0 - smoothstep(0.0, w.x, s - ROLL);
    vec2 low = q + way * (ROLL * asin(x) - max(s, 0.0));
    vec2 high = q + way * (ROLL * (PI - asin(x)) - min(s, 0.0) - s);
    float started = min(12.0 * min(t, 1.0 - t), 1.0);

    vec4 c = after(uv);
    c.rgb *= 1.0 - 0.45 * started * exp(-max(s - ROLL, 0.0) / 0.09);
    float front = there * covered(low, -half_side, half_side, w);
    vec4 face = before(low / vec2(ratio, 1.0) + 0.5);
    // The part that has been turned over throws its shadow on the rest.
    vec2 beyond = max(abs(high) - half_side, 0.0);
    face.rgb *= (1.0 - 0.3 * x * x) * (1.0 - 0.35 * started * exp(-length(beyond) / 0.05));
    c = mix(c, face + c * (1.0 - face.a), front);
    float back = there * covered(high, -half_side, half_side, w);
    vec4 turned = paper(high / vec2(ratio, 1.0) + 0.5);
    turned.rgb *= 1.0 - 0.3 * x * x - 0.1 * (1.0 - smoothstep(0.0, 0.35, abs(s) / ROLL));
    color = mix(c, turned + c * (1.0 - turned.a), back);
}";

/// Folded over twice, from the right and from the top, and thrown away.
pub const FOLD: &str = "
void main() {
    vec2 side = vec2(ratio, 1.0);
    float one = ease(clamp(at / 0.36, 0.0, 1.0));
    float two = ease(clamp((at - 0.36) / 0.28, 0.0, 1.0));
    float gone = max(at - 0.66, 0.0) / 0.3;
    // What is left moves to the middle, and then falls.
    vec2 q = (uv - 0.5) * side - vec2(0.0, 1.3 * gone * gone - 0.12 * sin(PI * min(2.0 * gone, 1.0)));
    q = (transpose(rolled(0.9 * gone * gone)) * vec3(q, 0.0)).xy / mix(1.0, 0.8, min(gone, 1.0));
    q += 0.25 * vec2(-ratio * one, two);
    vec2 w = breadth(q);

    vec2 low = vec2(-0.5 * ratio, two > 0.0 ? 0.0 : -0.5);
    vec2 high = vec2(0.0, 0.5);
    float angle = PI * (two > 0.0 ? two : one);
    mat3 turn = two > 0.0 ? tipped(angle) : swung(angle);
    vec3 p = met(q, vec3(0.0), turn);
    vec2 flap_low = two > 0.0 ? vec2(-0.5 * ratio, -0.5) : vec2(0.0, -0.5);
    vec2 flap_high = two > 0.0 ? vec2(0.0) : 0.5 * side;
    float flap = covered(p.xy, flap_low, flap_high, breadth(p.xy)) * p.z;

    vec4 c = after(uv);
    vec2 away = max(max(low - q, q - high), 0.0);
    c.rgb *= 1.0 - 0.4 * min(8.0 * at, 1.0) * exp(-length(away) / 0.06);

    vec4 rest = two > 0.0 ? paper(vec2(0.5 - q.x / ratio, q.y + 0.5)) : before(q / side + 0.5);
    float fold = two > 0.0 ? q.y : -q.x;
    rest.rgb *= 1.0 - 0.45 * sin(angle) * exp(-abs(fold) / 0.2);
    c = mix(c, rest + c * (1.0 - rest.a), covered(q, low, high, w));

    vec2 on = p.xy / side + 0.5;
    vec4 top = two > 0.0 ? paper(angle < 0.5 * PI ? vec2(1.0 - on.x, on.y) : on)
        : angle < 0.5 * PI ? before(on) : paper(on);
    top.rgb *= 0.72 + 0.28 * abs(cos(angle));
    color = mix(c, top + c * (1.0 - top.a), flap);
}";

/// Something hits the pane, cracks run through it, and the pieces fall, the nearest first.
pub const SHATTER: &str = "
const float PIECE = 0.25;
vec2 heart(vec2 cell) {
    return (cell + 0.5 + 0.8 * (vec2(chance(cell), chance(cell + 57.0)) - 0.5)) * PIECE;
}
void main() {
    vec2 side = vec2(ratio, 1.0);
    vec2 q = (uv - 0.5) * side;
    float w = fwidth(uv.y);
    vec2 hit = vec2(0.12 * ratio, -0.1);
    float reach = length(0.5 * side + abs(hit));
    float column = floor(q.x / PIECE);
    vec4 sum = vec4(0.0);
    for (int i = 0; i < 30; i++) {
        vec2 cell = vec2(column + float(i % 5) - 2.0, float(i / 5) - 3.0);
        vec2 middle = heart(cell);
        float own = chance(cell + 91.0);
        float fall = max(at - 0.13 - 0.26 * length(middle - hit) / reach - 0.07 * own, 0.0);
        vec2 p = q - middle - vec2(0.5 * (own - 0.5) * fall, 5.4 * fall * fall - 0.3 * fall);
        if (dot(p, p) > 1.7 * PIECE * PIECE) continue;
        // It turns, and tips about a line of its own, which makes it look narrower.
        float angle = 6.0 * (own - 0.5) * fall;
        p = mat2(cos(angle), -sin(angle), sin(angle), cos(angle)) * p;
        vec2 tip = vec2(cos(40.0 * own), sin(40.0 * own));
        float narrow = max(abs(cos(7.0 * fall * (0.4 + own))), 0.1);
        p += tip * dot(p, tip) * (1.0 / narrow - 1.0) + middle;
        // How far it is to the nearest other piece.
        float inner = 1.0;
        for (int k = 0; k < 9; k++) {
            if (k == 4) continue;
            vec2 other = heart(cell + vec2(float(k % 3), float(k / 3)) - 1.0);
            inner = min(inner, dot(0.5 * (middle + other) - p, normalize(other - middle)));
        }
        float shown = fall > 0.0
            ? clamp(inner / w + 0.5, 0.0, 1.0) * covered(p, -0.5 * side, 0.5 * side, vec2(w))
            : step(-1e-5, inner);
        if (shown <= 0.0) continue;
        vec2 on = p / side + 0.5;
        vec4 c = textureLod(first, vec2(on.x, 1.0 - on.y), 0.0);
        float cracked = smoothstep(0.0, 0.08, 10.0 * at * reach - length(p - hit));
        float edge = cracked * (1.0 - smoothstep(0.5, 1.5, inner / max(w, 0.0025)));
        float glint = 0.35 * (1.0 - narrow) + 0.6 * edge;
        c.rgb = mix(c.rgb, vec3(c.a), glint);
        sum += c * shown * (1.0 - sum.a);
    }
    color = sum + after(uv) * (1.0 - sum.a);
}";
