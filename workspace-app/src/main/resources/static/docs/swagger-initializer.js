window.onload = function () {
  window.ui = SwaggerUIBundle({
    url: "/openapi/workspace.yaml",
    validatorUrl: null,
    dom_id: "#swagger-ui",
    deepLinking: true,
    presets: [SwaggerUIBundle.presets.apis, SwaggerUIStandalonePreset],
    layout: "StandaloneLayout"
  });
};
