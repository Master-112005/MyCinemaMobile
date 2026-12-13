export const APP_NAME = 'MyCinema';
export const APP_VERSION = '1.1.1';
export const APP_ID = 'com.myplayer.cinema';

// Where the app looks for a new build. The GitHub API is the feed the WebView
// can actually read (it sends CORS headers); `UPDATE_FEED` is the same data
// published as a release asset, kept for self-hosted feeds and testing.
// `UPDATE_REPO` must stay public for anonymous checks to work.
export const UPDATE_REPO = 'Master-112005/MyPlayerMobile';
export const UPDATE_FEED = `https://github.com/${UPDATE_REPO}/releases/latest/download/update.json`;
export const UPDATE_API = `https://api.github.com/repos/${UPDATE_REPO}/releases/latest`;
export const UPDATE_INTERVAL = 6 * 60 * 60 * 1000; // 6 hours

// How many seconds a "continue watching" card must have behind it.
export const RESUME_MIN = 10;
export const CONTINUE_LIMIT = 12;
