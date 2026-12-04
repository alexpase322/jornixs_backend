package com.apv.chronotrack.platform;

import com.apv.chronotrack.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Anything under the platform path that no other controller answers. */
@RestController
public class PlatformNotFoundController {

    @RequestMapping("/api/platform/**")
    public void notFound() {
        throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found.");
    }
}
