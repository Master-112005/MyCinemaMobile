/**
 * Thin JS façade over the MyCinemaMedia Android plugin.
 *
 * The app itself talks to the plugin through `window.Capacitor.Plugins`, so
 * this module is only here to give editors/TypeScript users a typed handle and
 * to make the package importable like any other Capacitor plugin.
 */
import { registerPlugin } from '@capacitor/core';

const MyCinemaMedia = registerPlugin('MyCinemaMedia');

export default MyCinemaMedia;
export { MyCinemaMedia };
