package com.marsrut.studio

/**
 * What the map's bottom dock shows, and with it which map taps, drags and overlays apply. One mode
 * at a time: entering a mode leaves the previous one. Each mode keeps its data in its own field
 * (NavPlanState, OptPreviewState, ShortcutState); NavPlanState keeps A, B and the profile between visits.
 */
sealed interface DockMode {
    /** The selected route's card, or the empty card when there is no route. */
    data object RouteCard : DockMode

    /** Faster alternatives for the whole selected route. */
    data object OptimalPreview : DockMode

    /** The A → B planner, including the Konum tab's single-point pick. */
    data object NavPlanner : DockMode

    /** The 3-mode editor on the selected route. */
    data class Editor(val mode: EditMode) : DockMode
}
