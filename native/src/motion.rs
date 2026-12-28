use crate::transition_renderer::{TransitionPlan, duration_with_legacy, plan, plan_with_legacy};
use pinpoint_core::presentation::{Slide, TransitionLayer};
use pinpoint_core::transition::{LayerState, LegacyTransition, TransitionState, is_builtin};
use serde_json::json;

fn layers(state: TransitionState) -> [[f32; 8]; 4] {
    [
        state.actor,
        state.background,
        state.midground,
        state.foreground,
    ]
    .map(
        |LayerState {
             x,
             y,
             scale_x,
             scale_y,
             angle,
             angle_x,
             angle_y,
             opacity,
         }| [x, y, scale_x, scale_y, angle, angle_x, angle_y, opacity],
    )
}

fn whole_fade(slide: &Slide, legacy: Option<&LegacyTransition>) -> bool {
    (slide.transition == "fade"
        && matches!(
            slide.transition_layer,
            TransitionLayer::Default | TransitionLayer::All
        ))
        || (!slide.transition.is_empty() && !is_builtin(&slide.transition) && legacy.is_none())
}

pub fn sample(input: &str) -> Result<String, String> {
    let (previous, current, back, out, incoming): (Slide, Slide, bool, String, String) =
        serde_json::from_str(input).map_err(|e| e.to_string())?;
    let legacy = |s: &Slide, data: &str| {
        if is_builtin(&s.transition) || data.is_empty() {
            None
        } else {
            LegacyTransition::from_json(data).ok()
        }
    };
    let out = legacy(&previous, &out);
    let incoming = legacy(&current, &incoming);
    let a = out.as_ref();
    let b = incoming.as_ref();
    let out_ms = duration_with_legacy(&previous, false, back, a).as_millis() as u32;
    let in_ms = duration_with_legacy(&current, true, back, b).as_millis() as u32;
    let duration = out_ms.max(in_ms);
    // Keep the lower page opaque for a true source-over dissolve.
    let dissolve = out_ms > 0 && in_ms > 0 && whole_fade(&previous, a) && whole_fade(&current, b);
    let mut above = false;
    let mut frames = Vec::new();
    let mut curls = Vec::new();
    for i in 0..=60 {
        let t = i as f64 / 60.0;
        let frame = if a.is_none() && b.is_none() {
            plan(&previous, &current, back, t)
        } else {
            plan_with_legacy(&previous, &current, back, t, a, b)
        };
        match frame {
            TransitionPlan::Layers(mut pair) => {
                above = pair.previous_above;
                if dissolve {
                    pair.previous.actor.opacity = 1.0;
                }
                frames.push([layers(pair.previous), layers(pair.current)]);
            }
            TransitionPlan::PageCurl(pair) => {
                curls.push([
                    pair.previous.period,
                    pair.current.period,
                    pair.previous.angle,
                    pair.current.angle,
                ]);
            }
        }
    }
    if !curls.is_empty() {
        let outgoing = curls[60][0] > 0.0;
        let incoming = curls[0][1] > 0.0;
        above = outgoing && (!incoming || !back);
        if !outgoing && !incoming {
            return Ok(json!({"ms":0}).to_string());
        }
    }
    Ok(json!({"ms":duration,"above":above,"frames":frames,"curls":curls}).to_string())
}
