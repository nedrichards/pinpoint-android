use jni::{
    JNIEnv,
    objects::{JObject, JString},
    sys::jstring,
};
use pinpoint_core::{presentation, source, transition};

fn run(request: &str) -> Result<String, String> {
    let (mode, text) = request.split_once('\n').ok_or("Missing input")?;
    if mode == "parse" {
        let deck = presentation::parse(text, None, false).map_err(|e| e.to_string())?;
        let external: Vec<_> = deck
            .slides
            .iter()
            .map(|s| !transition::is_builtin(&s.transition))
            .collect();
        return Ok(serde_json::json!({"schema":1,"deck":deck,"external":external}).to_string());
    }
    if mode == "legacy" {
        return transition::LegacyTransition::from_json(text)
            .map(|_| String::new())
            .map_err(|e| e.to_string());
    }
    if mode == "motion" {
        let (mut slide, incoming, back, legacy): (presentation::Slide, bool, bool, String) =
            serde_json::from_str(text).map_err(|e| e.to_string())?;
        let custom = transition::LegacyTransition::from_json(&legacy).ok();
        if custom.is_none() && !transition::is_builtin(&slide.transition) {
            slide.transition = "fade".into();
        }
        let ms = if !transition::side_enabled(&slide, incoming) {
            0
        } else if slide.transition_duration_ms > 0 {
            slide.transition_duration_ms
        } else {
            match slide.transition.as_str() {
                "fade" | "spin" | "spin-bg" | "spin-text" => 800,
                "page-curl" => 2000,
                _ => custom.as_ref().map_or(1000, |t| t.duration(incoming, back)),
            }
        };
        let frames: Vec<_> = (0..=60)
            .map(|i| {
                let p = i as f64 / 60.;
                match &custom {
                    Some(t) => t.calculate(incoming, back, p),
                    None => transition::builtin_state(&slide, incoming, back, p),
                }
            })
            .collect();
        return Ok(serde_json::json!({"ms":ms,"frames":frames}).to_string());
    }
    let times: Vec<f64> = serde_json::from_str(mode).map_err(|e| e.to_string())?;
    source::apply_durations(text, &times).map_err(|_| "Slide count changed".into())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_pinpoint_Core_request(
    mut env: JNIEnv,
    _: JObject,
    input: JString,
) -> jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let value: String = env.get_string(&input).map_err(|e| e.to_string())?.into();
        run(&value)
    }))
    .unwrap_or_else(|_| Err("Invalid presentation".into()));
    match result {
        Ok(s) => env
            .new_string(s)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut()),
        Err(e) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", e);
            std::ptr::null_mut()
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_pinpoint_Core_mesh(
    env: JNIEnv,
    _: JObject,
    width: f32,
    height: f32,
    progress: f64,
    angle: f64,
) -> jni::sys::jfloatArray {
    if width <= 0. || height <= 0. || !(0.0..=1.0).contains(&progress) {
        return std::ptr::null_mut();
    }
    let (vertices, _) = pinpoint_core::page_curl::build_mesh(width, height, progress, angle);
    let coords: Vec<f32> = vertices
        .iter()
        .flat_map(|v| [(1. + v.x) * width / 2., (1. - v.y) * height / 2., v.shade])
        .collect();
    let Ok(arr) = env.new_float_array(coords.len() as i32) else {
        return std::ptr::null_mut();
    };
    if env.set_float_array_region(&arr, 0, &coords).is_err() {
        return std::ptr::null_mut();
    }
    arr.into_raw()
}
