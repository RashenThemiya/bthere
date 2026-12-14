package com.jobhub.repository.auth;

import com.jobhub.entity.auth.AuthenticationThrottle;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import java.util.Optional;

public interface AuthenticationThrottleRepository extends JpaRepository<AuthenticationThrottle,String> {
    @Modifying @Query(value="INSERT INTO authentication_throttle (throttle_key,attempts) VALUES (:key,0) ON DUPLICATE KEY UPDATE throttle_key=throttle_key",nativeQuery=true)
    void ensure(@Param("key") String key);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select t from AuthenticationThrottle t where t.throttleKey=:key")
    Optional<AuthenticationThrottle> lock(@Param("key") String key);
}
