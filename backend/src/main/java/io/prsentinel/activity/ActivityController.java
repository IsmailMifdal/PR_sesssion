package io.prsentinel.activity;

import io.prsentinel.auth.Viewer;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Journal d'activité de la console : connexions, changements de réglages, paiements. */
@RestController
public class ActivityController {

    static final int MAX_LIMIT = 200;

    private final ActivityLog log;

    public ActivityController(ActivityLog log) {
        this.log = log;
    }

    @GetMapping("/api/activity")
    public List<ActivityLog.Entry> list(@RequestAttribute(Viewer.ATTR) Viewer viewer,
            @RequestParam(required = false) String action, @RequestParam(required = false) Long installation,
            @RequestParam(defaultValue = "50") int limit, @RequestParam(defaultValue = "0") int offset) {
        String a = action != null && ActivityLog.ACTIONS.contains(action) ? action : null;
        return log.list(viewer, a, installation, Math.clamp(limit, 1, MAX_LIMIT), Math.max(0, offset));
    }
}
