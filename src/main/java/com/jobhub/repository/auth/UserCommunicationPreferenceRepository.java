package com.jobhub.repository.auth;
import com.jobhub.entity.auth.UserCommunicationPreference;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;
public interface UserCommunicationPreferenceRepository extends JpaRepository<UserCommunicationPreference,Long> {
    Optional<UserCommunicationPreference> findFirstByUserIdOrderByPreferenceId(Long userId);
}
