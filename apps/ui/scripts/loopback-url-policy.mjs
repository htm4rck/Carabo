// Match destinations, preserving harmless hostname checks in the shared HTTPS login client.
export const loopbackURL = /(?:https?:)?\/\/(?:localhost|127\.0\.0\.1|\[::1\])(?=[:/?#"'`\s]|$)/i;
