// Colours and fonts of the admin pages. After using a new Tailwind class in them, run from the project folder:
//   npx tailwindcss@3.4.19 -c frontend/tailwind/admin.config.js -i frontend/tailwind/admin.css -o frontend/static/css/admin.css --minify
module.exports = {
    content: ['./frontend/templates/layouts/admin.html', './frontend/templates/admin/**/*.html', './frontend/static/js/admin*.js'],
    ...{theme:{extend:{colors:{background:'#131313','on-surface':'#e5e2e1','on-surface-variant':'#d5c3b8',primary:'#f4bb92','primary-container':'#8b5e3c','on-primary-container':'#ffe3d1','surface-container':'#201f1f','surface-container-low':'#1c1b1b','surface-container-lowest':'#0e0e0e','surface-container-high':'#2a2a2a','surface-variant':'#353534','outline-variant':'#51443c',outline:'#9e8e84',tertiary:'#f0bd8b',secondary:'#efbc98',error:'#ffb4ab'},fontFamily:{sans:['Manrope','sans-serif'],display:['Archivo Narrow','sans-serif'],mono:['JetBrains Mono','monospace']}}}}
};
